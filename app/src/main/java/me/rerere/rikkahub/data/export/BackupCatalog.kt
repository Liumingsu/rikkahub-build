package me.rerere.rikkahub.data.export

/**
 * 全站备份补充范围与敏感信息提示。
 *
 * 目录名按各存储对象实际写入的 filesDir 子目录写字面量（各 Store 的常量都是 private）。
 * [EXTRA_USER_DATA_FOLDERS] 与 `BackupManager.SAVE_FOLDERS` 互补：把这一组追加进
 * SAVE_FOLDERS 后，`NESTED_ATTACHMENT_FOLDERS` 会自动带上它们，多级子目录也会原样恢复。
 * 每个目录都是她亲手产生、丢了回不来的存档；缓存/生成图片不在这里。
 */
object BackupCatalog {
    /** BackupManager.SAVE_FOLDERS 尚未包含、需要追加的用户存档目录（单层或多层）。 */
    val EXTRA_USER_DATA_FOLDERS: List<String> = listOf(
        "collection",       // 花谱藏品阶段（CollectionStore）
        "story",            // 剧本杀：sessions/*.json、books/<id>/...
        "books",            // 藏书阁书库与阅读进度（BookStore）
        "readui",           // 阅读袋子、摘录批注（ReadingBagStore）
        "gallery_imported", // 相册「从手机添加」索引与图片（GalleryImport）
        "lorebook",         // 世界书注入状态
        "persona",          // 人格维度（PersonaDims）
        "go",               // 围棋进度（TsumegoStore）
        "asr_voice_tuning", // 语音识别热词与唤醒校准（ASRVoiceTuningStore）
        "plugins",          // 已安装插件（PluginStore）
    )

    /** 导出/恢复前后的固定提示：备份含供应商密钥等隐私。 */
    const val SENSITIVE_DATA_WARNING: String = "导出/恢复对话、往昔、家园等；备份含密钥，别外发"
}
