package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.mediagen.model.MediaGenerationTask
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationManager
import me.rerere.mediagen.provider.MediaGenerationModel
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.MediaCreationFiles
import me.rerere.rikkahub.data.model.MediaCreationAsset
import me.rerere.rikkahub.data.model.MediaCreationAssetType
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.data.model.buildMediaGenerationRequest
import me.rerere.rikkahub.data.remote.RemoteFileStore
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/** 网关解析出的真实生成目标（当前设置里的供应商 + 模型 + 能力声明）。 */
data class ResolvedWorkshopTarget(
    val providerId: Uuid,
    val providerName: String,
    val modelUuid: Uuid,
    val modelId: String,
    val modelName: String,
    val kind: MediaKind,
    val setting: MediaGenerationProviderSetting,
    val model: MediaGenerationModel,
    val capabilities: MediaGenerationCapabilities,
)

/**
 * 工坊的 Android 端网关：复用既有 [MediaGenerationManager] / [RemoteFileStore] / [MediaCreationFiles]，
 * 不新增任何生成协议实现。Runner 的所有「什么时候提交 / 何时重试」逻辑都留在 [WorkshopRunner]。
 */
class MediaWorkshopGateway(
    private val settingsStore: SettingsStore,
    private val slotStore: ReferenceSlotStore,
    private val remoteFileStore: RemoteFileStore,
    private val filesDir: File,
    private val manager: MediaGenerationManager = MediaGenerationManager(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build(),
) : WorkshopGateway<ResolvedWorkshopTarget> {
    override suspend fun resolve(task: WorkshopTask): ResolvedWorkshopTarget {
        val settings: Settings = settingsStore.awaitLoaded()
        val providerUuid = runCatching { Uuid.parse(task.providerId) }.getOrNull()
            ?: throw WorkshopGatewayException("任务记录的供应商 id 不合法（${task.providerId}），请删除该任务后重新提交")
        val modelUuid = runCatching { Uuid.parse(task.modelUuid) }.getOrNull()
            ?: throw WorkshopGatewayException("任务记录的模型 id 不合法（${task.modelUuid}），请删除该任务后重新提交")
        val provider = settings.mediaGenerationProviders.firstOrNull { it.id == providerUuid }
            ?: throw WorkshopGatewayException("任务使用的供应商「${task.providerName}」已被删除，请删除该任务后用当前设置重新提交")
        val model = provider.models.firstOrNull { it.id == modelUuid }
            ?: throw WorkshopGatewayException("任务使用的模型「${task.modelName}」已被删除，请删除该任务后用当前设置重新提交")
        if (model.kind != task.kind) {
            throw WorkshopGatewayException("模型「${task.modelName}」的类型已变成 ${model.kind}，与任务类型 ${task.kind} 不符，无法继续。请删除该任务后重新提交")
        }
        val capabilities = provider.capabilities(model.kind)
            ?: throw WorkshopGatewayException("当前供应商「${provider.name.ifBlank { task.providerName }}」已不支持 ${WorkshopPlanner.kindLabel(task.kind)}生成")
        return ResolvedWorkshopTarget(
            providerId = provider.id,
            providerName = provider.name,
            modelUuid = model.id,
            modelId = model.modelId,
            modelName = model.displayName.ifBlank { model.modelId },
            kind = task.kind,
            setting = provider,
            model = model,
            capabilities = capabilities,
        )
    }

    override suspend fun prepareInputs(task: WorkshopTask, target: ResolvedWorkshopTarget): List<String> {
        val result = ArrayList<String>(task.assets.size)
        for (asset in task.assets) {
            val file = slotStore.resolvePrivateFile(asset.path)
            if (!file.isFile || file.length() == 0L) {
                throw WorkshopGatewayException("参考图文件已丢失或为空（${asset.path}）。请重新设置参考图槽位「${task.referenceSlot ?: "未命名"}」后再试")
            }
            if (target.capabilities.requiresRemoteInputs) {
                if (!remoteFileStore.isConfigured) {
                    throw WorkshopGatewayException("当前模型要求参考图是公网地址，但远程素材存储（S3）还没有配置。请先到 设置 → 远程存储 完成配置，或换一个接受本地图片的模型")
                }
                val uploaded = remoteFileStore.upload(file).getOrElse { e ->
                    throw WorkshopGatewayException("上传参考图失败（${file.name}）：${e.message?.takeIf(String::isNotBlank) ?: e.javaClass.simpleName}")
                }
                if (uploaded.url.isBlank()) {
                    throw WorkshopGatewayException("上传参考图后没有拿到下载地址（${file.name}），请检查远程存储配置")
                }
                result += uploaded.url
            } else {
                result += file.absolutePath
            }
        }
        return result
    }

    override suspend fun create(task: WorkshopTask, target: ResolvedWorkshopTarget, inputUrls: List<String>): MediaGenerationTask {
        val params = MediaCreationParams(
            count = if (task.kind == MediaKind.IMAGE) task.count else null,
            resolution = task.resolution,
            aspectRatio = task.aspectRatio,
            durationSeconds = task.durationSeconds,
            generateAudio = task.generateAudio,
            watermark = task.watermark,
            seed = task.seed,
        )
        val assets = task.assets.map { MediaCreationAsset(path = it.path, type = MediaCreationAssetType.IMAGE, role = it.role) }
        if (assets.size != inputUrls.size) {
            throw WorkshopGatewayException("输入素材数量与地址数量不一致（${assets.size} vs ${inputUrls.size}），未提交")
        }
        val request = buildMediaGenerationRequest(
            prompt = task.prompt,
            params = params,
            assets = assets,
            inputUrls = inputUrls,
            capabilities = target.capabilities,
        )
        return manager.create(target.setting, target.model, request).getOrThrow()
    }

    override suspend fun query(task: WorkshopTask, target: ResolvedWorkshopTarget, remoteTaskId: String): MediaGenerationTask =
        manager.query(target.setting, target.model, remoteTaskId).getOrThrow()

    override suspend fun downloadOutput(task: WorkshopTask, target: ResolvedWorkshopTarget, index: Int, remote: WorkshopRemoteOutput, targetFile: File) {
        val stagedPath = remote.stagedPath
        if (!stagedPath.isNullOrBlank()) {
            val staged = slotStore.resolvePrivateFile(stagedPath)
            if (staged.isFile && staged.length() > 0L) {
                targetFile.parentFile?.mkdirs()
                staged.copyTo(targetFile, overwrite = true)
                return
            }
        }
        val url = remote.url
        if (url.isNullOrBlank()) {
            throw WorkshopGatewayException("第 ${index + 1} 个产出没有可用的下载地址")
        }
        val scheme = url.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") {
            throw WorkshopGatewayException("第 ${index + 1} 个产出的下载地址不是 http(s)：$url")
        }
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url)
            target.setting.downloadHeaders(url).forEach { (key, value) -> builder.header(key, value) }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw WorkshopGatewayException("下载第 ${index + 1} 个产出失败：HTTP ${response.code}")
                }
                val body = response.body
                val declared = body.contentLength()
                if (declared > MAX_DOWNLOAD_BYTES) {
                    throw WorkshopGatewayException("第 ${index + 1} 个产出过大（$declared 字节），已停止下载")
                }
                targetFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_DOWNLOAD_BYTES) {
                                throw WorkshopGatewayException("第 ${index + 1} 个产出超过 ${MAX_DOWNLOAD_BYTES / 1024 / 1024}MB 上限，已停止下载")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
        }
    }

    override suspend fun finishOutput(task: WorkshopTask, target: ResolvedWorkshopTarget, index: Int, remote: WorkshopRemoteOutput, file: File): WorkshopOutput = withContext(Dispatchers.IO) {
        val relative = slotStore.toRelative(file)
        val mime = remote.mimeType.ifBlank { if (task.kind == MediaKind.VIDEO) "video/mp4" else "image/png" }
        if (task.kind == MediaKind.VIDEO) {
            val info = runCatching { MediaCreationFiles.videoInfo(file) }.getOrNull()
            val poster = File(file.parentFile, "poster-$index.jpg")
            val posterOk = runCatching { MediaCreationFiles.extractFrame(file, poster, last = false) }.getOrDefault(false) && poster.isFile && poster.length() > 0L
            WorkshopOutput(
                path = relative,
                mimeType = mime,
                isVideo = true,
                width = info?.width,
                height = info?.height,
                durationSeconds = info?.durationSeconds ?: remote.durationSeconds,
                posterPath = if (posterOk) runCatching { slotStore.toRelative(poster) }.getOrNull() else null,
            )
        } else {
            val info = runCatching { MediaCreationFiles.imageInfo(file) }.getOrNull()
            WorkshopOutput(
                path = relative,
                mimeType = mime,
                isVideo = false,
                width = info?.width,
                height = info?.height,
            )
        }
    }

    private companion object {
        const val MAX_DOWNLOAD_BYTES = 1024L * 1024L * 1024L
    }
}
