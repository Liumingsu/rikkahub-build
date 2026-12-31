package me.rerere.rikkahub.data.usage

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 单个会话的回执文件。版本号用于未来格式演进；未知字段忽略、缺省字段走默认值。 */
@Serializable
data class TurnReceiptFile(
    val version: Int = VERSION,
    val entries: List<TurnReceiptEntry> = emptyList(),
) {
    companion object {
        const val VERSION: Int = 1
    }
}

/** 共享的未完成回合（流式生成中/等待审批）暂存；按 (conversationId, turnId) 的 id 键存。 */
@Serializable
data class TurnReceiptPendingFile(
    val version: Int = VERSION,
    val entries: Map<String, TurnReceiptEntry> = emptyMap(),
) {
    companion object {
        const val VERSION: Int = 1
    }
}

/**
 * SharedPreferences 里 JSON 字符串与领域对象之间的编解码（纯 JVM，可在单测直接跑）。
 *
 * 兼容策略：
 * - 读取失败（null/空串/损坏 JSON）返回 null，由调用方决定回退（不崩溃、不把损坏内容当空写回）；
 * - 未知字段忽略（ignoreUnknownKeys），后续版本加字段不会让旧版本读崩；
 * - 新字段必须有默认值（本文件所有 @Serializable 类均已满足）；
 * - explicitNulls=false：null 字段不写出，旧/新读取都等价于默认 null。
 */
object TurnReceiptCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    fun encodeFile(file: TurnReceiptFile): String = json.encodeToString(TurnReceiptFile.serializer(), file)

    fun decodeFile(raw: String?): TurnReceiptFile? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(TurnReceiptFile.serializer(), raw)
        } catch (_: Exception) {
            null
        }
    }

    fun encodeEntries(entries: List<TurnReceiptEntry>): String = encodeFile(TurnReceiptFile(entries = entries))

    fun decodeEntries(raw: String?): List<TurnReceiptEntry>? = decodeFile(raw)?.entries

    fun encodePending(entries: Map<String, TurnReceiptEntry>): String =
        json.encodeToString(TurnReceiptPendingFile.serializer(), TurnReceiptPendingFile(entries = entries))

    fun decodePending(raw: String?): Map<String, TurnReceiptEntry>? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(TurnReceiptPendingFile.serializer(), raw).entries
        } catch (_: Exception) {
            null
        }
    }

    fun encodeSettings(settings: TurnReceiptSettings): String =
        json.encodeToString(TurnReceiptSettings.serializer(), settings)

    fun decodeSettings(raw: String?): TurnReceiptSettings? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(TurnReceiptSettings.serializer(), raw)
        } catch (_: Exception) {
            null
        }
    }
}
