package me.rerere.rikkahub.ui.pages.notice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.rikkahub.data.notice.NoticeListenerService
import me.rerere.rikkahub.data.notice.NoticeStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticePage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var enabled by remember { mutableStateOf(NoticeListenerService.isEnabled(context)) }
    var posts by remember { mutableStateOf(NoticeStore.snapshot()) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        NoticeStore.load(context)
        posts = NoticeStore.snapshot()
        enabled = NoticeListenerService.isEnabled(context)
    }

    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("通知") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                CardGroup(title = { Text("权限") }) {
                    item(
                        onClick = {
                            NoticeListenerService.openSettings(context)
                            message = "授权回来之后，这页会自动跟着变"
                        },
                        leadingContent = { Icon(HugeIcons.Notification01, contentDescription = null) },
                        headlineContent = {
                            Text(if (enabled) "已经在听了" else "还没给权限")
                        },
                        supportingContent = {
                            Text(
                                if (enabled) {
                                    "点一下可以去系统设置里关掉"
                                } else {
                                    "点一下去系统设置里允许小机读取通知"
                                }
                            )
                        },
                    )
                }
            }

            if (posts.isEmpty()) {
                item {
                    CardGroup {
                        item(
                            headlineContent = { Text("还没有记录") },
                            supportingContent = {
                                Text("给了权限之后，别的应用弹的通知会留在这里，最近两百条")
                            },
                        )
                    }
                }
            } else {
                item {
                    CardGroup(title = { Text("最近 ${posts.size} 条") }) {
                        posts.take(60).forEach { post ->
                            item(
                                leadingContent = {
                                    Icon(HugeIcons.Notification01, contentDescription = null)
                                },
                                headlineContent = {
                                    Text(post.title.ifBlank { post.appLabel })
                                },
                                supportingContent = {
                                    Text(
                                        buildString {
                                            append(post.appLabel)
                                            append(" · ")
                                            append(fmt.format(Date(post.at)))
                                            if (post.text.isNotBlank()) {
                                                append("\n")
                                                append(post.text)
                                            }
                                        }
                                    )
                                },
                            )
                        }
                    }
                }

                item {
                    CardGroup {
                        item(
                            onClick = {
                                NoticeStore.clear(context)
                                posts = emptyList()
                                message = "清空了"
                            },
                            leadingContent = { Icon(HugeIcons.Delete01, contentDescription = null) },
                            headlineContent = { Text("全部清掉") },
                        )
                    }
                }
            }
        }
    }
}
