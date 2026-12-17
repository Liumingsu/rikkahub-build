package me.rerere.rikkahub.data.sync.importer

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting

/**
 * 供应商批量导入：吃纯文本 / JSON / 加密文件。
 *
 * 明文格式（一行一个，# 是注释，第四列模型可留空）：
 *   硅基流动 | https://api.siliconflow.cn/v1 | sk-xxx | model-a, model-b
 *
 * 加密格式：ELOWEN1:<base64(iv + 密文)>
 */
object TxtProviderImporter {

    private const val PREFIX = "ELOWEN1:"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class Entry(
        val name: String,
        val baseUrl: String,
        val apiKey: String,
        val models: List<String> = emptyList(),
    )

    data class ParseResult(
        val entries: List<Entry> = emptyList(),
        val errors: List<String> = emptyList(),
    )

    data class MergeResult(
        val providers: List<ProviderSetting>,
        val added: Int,
        val updated: Int,
        val skipped: Int,
    )

    fun isEncrypted(text: String): Boolean = text.trimStart().startsWith(PREFIX)

    // ------------------------------------------------------------------
    // 解析
    // ------------------------------------------------------------------

    /** 解析文本；如果是加密文件，必须给对密码。 */
    fun parse(raw: String, password: String? = null): ParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return ParseResult(errors = listOf("文件是空的"))

        if (isEncrypted(text)) {
            if (password.isNullOrEmpty()) {
                return ParseResult(errors = listOf("这是加密文件，需要密码"))
            }
            val plain = runCatching {
                decrypt(text.substringAfter(PREFIX).trim(), password)
            }.getOrElse {
                return ParseResult(errors = listOf("密码不对，或者文件损坏"))
            }
            return parsePlain(plain)
        }
        return parsePlain(text)
    }

    private fun parsePlain(text: String): ParseResult {
        val trimmed = text.trim()
        return if (trimmed.startsWith("[")) parseJsonArray(trimmed) else parseLines(trimmed)
    }

    private fun parseLines(text: String): ParseResult {
        val entries = mutableListOf<Entry>()
        val errors = mutableListOf<String>()
        text.lineSequence().forEachIndexed { index, lineRaw ->
            val line = lineRaw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val cells = line.split('|').map { it.trim() }
            if (cells.size < 3) {
                errors.add("第 ${index + 1} 行：至少要三段（名称 | 地址 | key）")
                return@forEachIndexed
            }
            val name = cells[0]
            val baseUrl = cells[1].trimEnd('/')
            val key = cells[2]
            if (name.isEmpty() || baseUrl.isEmpty() || key.isEmpty()) {
                errors.add("第 ${index + 1} 行：有空的字段")
                return@forEachIndexed
            }
            if (!baseUrl.startsWith("http")) {
                errors.add("第 ${index + 1} 行：地址不是 http 开头")
                return@forEachIndexed
            }
            val models = cells.getOrNull(3)
                ?.split(',', '，')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
            entries.add(Entry(name, baseUrl, key, models))
        }
        return ParseResult(entries, errors)
    }

    private fun parseJsonArray(text: String): ParseResult {
        val errors = mutableListOf<String>()
        return try {
            val array = json.parseToJsonElement(text).jsonArray
            val entries = array.mapIndexedNotNull { index, element ->
                val obj = (element as? JsonObject) ?: run {
                    errors.add("第 ${index + 1} 项：不是对象")
                    return@mapIndexedNotNull null
                }
                val name = obj.str("name") ?: obj.str("display_name")
                val baseUrl = obj.str("base_url") ?: obj.str("baseUrl") ?: obj.str("base_api")
                val key = obj.str("api_key") ?: obj.str("apiKey") ?: obj.str("key")
                if (name.isNullOrBlank() || baseUrl.isNullOrBlank() || key.isNullOrBlank()) {
                    errors.add("第 ${index + 1} 项：缺 name / base_url / api_key")
                    return@mapIndexedNotNull null
                }
                val models = (obj["models"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.filter { it.isNotBlank() }
                    ?: emptyList()
                Entry(name, baseUrl.trimEnd('/'), key, models)
            }
            ParseResult(entries, errors)
        } catch (e: Exception) {
            ParseResult(errors = listOf("JSON 解析失败：${e.message ?: ""}"))
        }
    }

    private fun JsonObject.str(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    // ------------------------------------------------------------------
    // 合并
    // ------------------------------------------------------------------

    /** 按 base_url 合并：同地址更新 key，完全一样跳过，其余新增。 */
    fun merge(existing: List<ProviderSetting>, entries: List<Entry>): MergeResult {
        val result = existing.toMutableList()
        var added = 0
        var updated = 0
        var skipped = 0

        entries.forEach { entry ->
            val index = result.indexOfFirst { provider ->
                provider.baseUrlOrNull()?.trimEnd('/') == entry.baseUrl
            }
            if (index < 0) {
                result.add(
                    ProviderSetting.OpenAI().copy(
                        name = entry.name,
                        apiKey = entry.apiKey,
                        baseUrl = entry.baseUrl,
                        models = entry.models.map { model ->
                            Model(modelId = model, displayName = model)
                        },
                    )
                )
                added++
            } else {
                val old = result[index]
                if (old.apiKeyOrNull() == entry.apiKey) {
                    skipped++
                } else {
                    result[index] = when (old) {
                        is ProviderSetting.OpenAI -> old.copy(apiKey = entry.apiKey)
                        else -> old
                    }
                    updated++
                }
            }
        }
        return MergeResult(result, added, updated, skipped)
    }

    private fun ProviderSetting.baseUrlOrNull(): String? = when (this) {
        is ProviderSetting.OpenAI -> baseUrl
        is ProviderSetting.Google -> baseUrl
        is ProviderSetting.Claude -> baseUrl
        else -> null
    }

    private fun ProviderSetting.apiKeyOrNull(): String? = when (this) {
        is ProviderSetting.OpenAI -> apiKey
        is ProviderSetting.Google -> apiKey
        is ProviderSetting.Claude -> apiKey
        else -> null
    }

    /** 把当前所有提供商导成明文行格式。 */
    fun toText(providers: List<ProviderSetting>): String = buildString {
        appendLine("# 名称 | base_url | api_key | 模型（逗号分隔，可留空）")
        providers.forEach { provider ->
            val baseUrl = provider.baseUrlOrNull() ?: return@forEach
            val key = provider.apiKeyOrNull() ?: return@forEach
            val models = provider.models.joinToString(", ") { it.modelId }
            appendLine("${provider.name} | $baseUrl | $key | $models")
        }
    }

    // ------------------------------------------------------------------
    // 加密
    // ------------------------------------------------------------------

    fun encrypt(plain: String, password: String): String {
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt),
            GCMParameterSpec(TAG_BITS, iv),
        )
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val payload = salt + iv + cipherText
        return PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun decrypt(payload: String, password: String): String {
        val data = Base64.decode(payload, Base64.NO_WRAP)
        require(data.size > SALT_LEN + IV_LEN) { "数据太短" }
        val salt = data.copyOfRange(0, SALT_LEN)
        val iv = data.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val cipherText = data.copyOfRange(SALT_LEN + IV_LEN, data.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(password, salt),
            GCMParameterSpec(TAG_BITS, iv),
        )
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }
}
