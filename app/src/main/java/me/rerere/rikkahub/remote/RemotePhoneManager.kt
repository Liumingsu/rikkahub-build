package me.rerere.rikkahub.remote

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.tools.local.PhoneUseSession
import me.rerere.rikkahub.data.ai.tools.local.isAppInForeground
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.random.Random

private const val TAG = "RemotePhoneManager"

data class RemotePhoneState(
    val isRunning: Boolean = false,
    val port: Int = 8765,
    val addresses: List<String> = emptyList(),
    val error: String? = null,
)

fun generateRemotePhoneToken(): String = buildString {
    repeat(32) { append("0123456789abcdef"[Random.nextInt(16)]) }
}

class RemotePhoneManager(
    private val context: Context,
    private val appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val phoneUseManager: PhoneUseManager,
) {
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var session: PhoneUseSession? = null
    private val _state = MutableStateFlow(RemotePhoneState())
    val state: StateFlow<RemotePhoneState> = _state.asStateFlow()

    fun startIfEnabled() {
        appScope.launch {
            val settings = runCatching { settingsStore.awaitLoaded() }.getOrNull() ?: return@launch
            if (settings.remotePhoneEnabled) start(settings.remotePhonePort)
        }
    }

    fun ensureRunning() {
        appScope.launch {
            val settings = runCatching { settingsStore.awaitLoaded() }.getOrNull() ?: return@launch
            if (!settings.remotePhoneEnabled) return@launch
            if (server != null) return@launch
            if (settings.remotePhoneToken.isBlank()) {
                settingsStore.update { it.copy(remotePhoneToken = generateRemotePhoneToken()) }
            }
            start(settings.remotePhonePort)
        }
    }

    fun restart() {
        appScope.launch {
            stopInternal()
            val settings = runCatching { settingsStore.awaitLoaded() }.getOrNull() ?: return@launch
            if (settings.remotePhoneEnabled) start(settings.remotePhonePort)
        }
    }

    fun stop() {
        stopInternal()
        _state.value = RemotePhoneState(isRunning = false)
    }

    private fun stopInternal() {
        runCatching { server?.stop(300, 1000) }
        server = null
        session = null
    }

    private suspend fun start(port: Int) {
        stopInternal()
        val p = if (port in 1024..65535) port else 8765
        try {
            ServerSocket(p).close()
        } catch (e: Exception) {
            _state.value = RemotePhoneState(isRunning = false, port = p, error = "端口 $p 被别的服务占用了，换一个端口再试")
            return
        }
        val sess = PhoneUseSession(
            ownPackageName = context.packageName,
            manager = phoneUseManager,
            saveScreenshot = { bytes -> Base64.encodeToString(bytes, Base64.NO_WRAP) },
            isFloatingWindowOn = { true },
            isCheckedInSystem = { isPhoneUseCheckedInSystem(context) },
            isSelfInForeground = { isAppInForeground() },
        )
        session = sess
        val json = Json { ignoreUnknownKeys = true }
        val tokenSource = { settingsStore.settingsFlow.value.remotePhoneToken }
        val srv = embeddedServer(CIO, port = p, host = "0.0.0.0") {
            routing {
                get("/phone/ping") {
                    if (!authorized(call, tokenSource())) {
                        call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
                        return@get
                    }
                    call.respondText(
                        buildJsonObject {
                            put("ok", true)
                            put("brand", Build.BRAND)
                            put("model", Build.MODEL)
                        }.toString(),
                        ContentType.Application.Json,
                    )
                }
                post("/phone/tool") {
                    if (!authorized(call, tokenSource())) {
                        call.respondText(
                            buildJsonObject { put("error", "unauthorized") }.toString(),
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized,
                        )
                        return@post
                    }
                    val body = runCatching { call.receiveText() }.getOrNull().orEmpty()
                    val reply = runCatching {
                        val params = json.parseToJsonElement(body).jsonObject
                        val parts = sess.execute(params)
                        buildJsonObject {
                            val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                            if (text.isNotBlank()) put("text", text)
                            parts.filterIsInstance<UIMessagePart.Image>().firstOrNull()?.url?.let {
                                put("imageBase64", it)
                            }
                        }.toString()
                    }.getOrElse { e ->
                        buildJsonObject { put("error", e.message ?: "备用手机这边出错了") }.toString()
                    }
                    call.respondText(reply, ContentType.Application.Json)
                }
            }
        }
        try {
            srv.start(wait = false)
            server = srv
            _state.value = RemotePhoneState(isRunning = true, port = p, addresses = localAddresses(p))
        } catch (t: Throwable) {
            Log.e(TAG, "remote phone start failed", t)
            session = null
            _state.value = RemotePhoneState(isRunning = false, port = p, error = t.message ?: "启动失败")
        }
    }

    private fun authorized(call: ApplicationCall, token: String): Boolean {
        if (token.isBlank()) return false
        val header = call.request.headers["Authorization"] ?: return false
        if (!header.startsWith("Bearer ")) return false
        val supplied = header.removePrefix("Bearer ").trim()
        return MessageDigest.isEqual(supplied.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    private fun localAddresses(port: Int): List<String> = runCatching {
        java.util.Collections.list(NetworkInterface.getNetworkInterfaces())
            .flatMap { java.util.Collections.list(it.inetAddresses) }
            .filter { !it.isLoopbackAddress && it.isSiteLocalAddress && it.hostAddress != null }
            .map { "http://${it.hostAddress}:$port" }
            .distinct()
    }.getOrDefault(emptyList())
}
