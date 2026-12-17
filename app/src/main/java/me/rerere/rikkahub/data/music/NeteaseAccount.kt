package me.rerere.rikkahub.data.music

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 网易云账号与本机自建网易云 API 的连接配置。
 *
 * 只在音乐页「一起听歌」里由用户填写；Cookie 只存 filesDir 下的私有文件（仅本人可读），
 * 不进日志、不上传，也不放进备份建议里。
 */
@Serializable
data class NeteaseAccountConfig(
    val apiBase: String = "",
    val cookie: String = "",
    val uid: String = "",
    val partnerUid: String = "",
) {
    val isConfigured: Boolean
        get() = apiBase.startsWith("http://") || apiBase.startsWith("https://")

    val hasLogin: Boolean
        get() = isConfigured && cookie.isNotBlank()

    /** 读私信 / 接受一起听邀请前需要的配置是否齐了。 */
    val canReadPrivate: Boolean
        get() = hasLogin && uid.isNotBlank() && partnerUid.isNotBlank()
}

internal object NeteaseAccountStore {
    private const val DIR_NAME = "music_account"
    private const val FILE_NAME = "account.json"

    private val lock = Any()
    private val _config = MutableStateFlow(NeteaseAccountConfig())
    val config: StateFlow<NeteaseAccountConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val saved = SafeMusicFiles.readJsonOrNull(file(context), NeteaseAccountConfig.serializer())
            _config.value = if (saved == null) {
                NeteaseAccountConfig()
            } else {
                saved.copy(
                    apiBase = normalizeApiBase(saved.apiBase).orEmpty(),
                    cookie = normalizeCookie(saved.cookie),
                    uid = saved.uid.trim(),
                    partnerUid = saved.partnerUid.trim(),
                )
            }
            loaded = true
        }
    }

    fun current(context: Context): NeteaseAccountConfig {
        ensureLoaded(context)
        return _config.value
    }

    fun update(
        context: Context,
        transform: (NeteaseAccountConfig) -> NeteaseAccountConfig,
    ): Result<NeteaseAccountConfig> {
        ensureLoaded(context)
        return runCatching {
            synchronized(lock) {
                val raw = transform(_config.value)
                val base = normalizeApiBase(raw.apiBase)
                    ?: throw IllegalArgumentException("网易云 API 地址要以 http:// 或 https:// 开头")
                if (raw.cookie.contains('\r') || raw.cookie.contains('\n')) {
                    throw IllegalArgumentException("Cookie 里不能有换行")
                }
                val next = raw.copy(
                    apiBase = base,
                    cookie = normalizeCookie(raw.cookie),
                    uid = raw.uid.trim(),
                    partnerUid = raw.partnerUid.trim(),
                )
                SafeMusicFiles.writeAtomic(
                    file(context),
                    musicJson.encodeToString(NeteaseAccountConfig.serializer(), next),
                    ownerOnly = true,
                )
                _config.value = next
                next
            }
        }
    }

    fun clearCookie(context: Context): Result<Unit> =
        update(context) { it.copy(cookie = "") }.map { }

    /** 合法返回去掉尾部斜杠的地址；留空合法（表示关闭）；格式不对返回 null。 */
    fun normalizeApiBase(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (value.isEmpty()) return ""
        return if (value.startsWith("http://") || value.startsWith("https://")) value else null
    }

    fun normalizeCookie(raw: String): String =
        raw.replace("\r", "").replace("\n", "").trim()
}

/**
 * 日志和错误提示统一脱敏：不把 Cookie、令牌和长串秘密写进日志。
 * 普通中文提示不受影响。
 */
internal object CredentialRedactor {
    private val COOKIE_PAIR = Regex(
        "(?i)(MUSIC_U|__csrf|MUSIC_A|token|cookie|authorization)\\s*[=:]\\s*([^;\\s,]+)",
    )
    private val LONG_SECRET = Regex("[A-Za-z0-9_\\-]{24,}")

    fun redact(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var out = raw.replace(COOKIE_PAIR, "$1=***")
        out = out.replace(LONG_SECRET, "***")
        return out.take(200)
    }
}
