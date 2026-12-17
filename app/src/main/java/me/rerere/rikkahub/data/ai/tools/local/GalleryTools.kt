package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.gallery.GalleryImport

/**
 * 相册给先生的只读分组工具：能看相册里有什么、各来源多少张，不能增删改图。
 * 和 GardenTools 一样始终可用，不需要在助手设置里单独勾选。
 */
internal fun buildGalleryTools(context: Context, filesManager: FilesManager): List<Tool> = listOf(
    galleryRecentTool(context, filesManager),
)

private val GALLERY_FOLDER_LABELS = mapOf(
    "upload" to "我发的",
    "media_creation" to "创作的",
    "tool_outputs" to "工具",
    "gallery_imported" to "从手机添加",
    "his" to "他留的",
)

private fun galleryRecentTool(context: Context, filesManager: FilesManager): Tool = Tool(
    name = "gallery_recent",
    description = """
        Look at the shared gallery (相册): total count, counts grouped by source folder, and the most
        recent images with id / folder / name / size / time. Read-only; you cannot add, delete or
        send images with this tool. Folders: upload (she sent in chat), media_creation (created in
        media creation), tool_outputs (images from tools), gallery_imported (added from phone).
        Use when she asks what is in the gallery or to look up a photo she mentioned.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("folder", buildJsonObject {
                    put("type", "string")
                    put("description", "upload | media_creation | tool_outputs | gallery_imported, or omit for all")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "Max images to list, default 20, max 60")
                })
            },
            required = listOf<String>(),
        )
    },
    execute = {
        val args = it.jsonObject
        val limit = (args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 20).coerceIn(1, 60)
        val folderArg = args["folder"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val folders = if (folderArg.isNotBlank()) {
            listOf(folderArg)
        } else {
            listOf("upload", "media_creation", "tool_outputs", "gallery_imported")
        }
        val all = ArrayList<ManagedFileEntity>()
        for (folder in folders) {
            val rows: List<ManagedFileEntity>? = if (folder == "gallery_imported") {
                runCatching {
                    GalleryImport.ensureLoaded(context)
                    GalleryImport.asGalleryEntities(context, GalleryImport.state().value)
                }.getOrNull()
            } else {
                runCatching { filesManager.list(folder) }.getOrNull()
            }
            rows?.filter { it.mimeType.startsWith("image/", ignoreCase = true) }?.let { all.addAll(it) }
        }
        val sorted = all.distinctBy { it.id }.sortedByDescending { it.createdAt }
        val shown = sorted.take(limit)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        val payload = buildJsonObject {
            put("success", true)
            put("total", sorted.size)
            put("shown", shown.size)
            put("groups", buildJsonArray {
                sorted.groupBy { it.folder }.entries.sortedByDescending { it.value.size }.forEach { (folder, list) ->
                    add(buildJsonObject {
                        put("folder", folder)
                        put("label", GALLERY_FOLDER_LABELS[folder] ?: folder)
                        put("count", list.size)
                    })
                }
            })
            put("images", buildJsonArray {
                shown.forEach { entity ->
                    add(buildJsonObject {
                        put("id", entity.id)
                        put("folder", entity.folder)
                        put("label", GALLERY_FOLDER_LABELS[entity.folder] ?: entity.folder)
                        put("name", entity.displayName)
                        put("size_bytes", entity.sizeBytes)
                        put("created_at", fmt.format(Date(entity.createdAt)))
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
