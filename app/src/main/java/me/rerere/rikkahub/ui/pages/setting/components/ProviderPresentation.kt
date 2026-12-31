package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SILICON_FLOW_PROVIDER_ID
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock

/**
 * 供应商详情页顶部的描述。
 *
 * 硅基流动的文案带 Markdown 加粗和链接，原先由数据层的 `DefaultProviders.kt` 直接调用
 * [MarkdownBlock] 渲染，会让 `data` 反向依赖 `ui`；现在数据层只保留供应商配置，这里按内置
 * 供应商 id 渲染同一段文案（仍取自 `silicon_flow_description` / `silicon_flow_website` 资源），
 * 显示效果与改造前保持一致。其他内置供应商的描述仍由 [ProviderSetting.description] 提供。
 */
@Composable
fun ProviderDescription(
    provider: ProviderSetting,
    modifier: Modifier = Modifier,
) {
    when (provider.id) {
        SILICON_FLOW_PROVIDER_ID -> MarkdownBlock(
            content = """
                ${stringResource(R.string.silicon_flow_description)}
                ${stringResource(R.string.silicon_flow_website)}
            """.trimIndent(),
            modifier = modifier,
        )

        else -> provider.description()
    }
}
