package me.rerere.rikkahub.ui.pages.radio

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.widget.RadioWidgetProvider
import me.rerere.rikkahub.widget.RadioWidgetStore
import java.time.LocalTime

/**
 * 电台页：看四个台、今天的节目单，顺手收藏。
 *
 * 播放先只占位（点一下提示还没接），选台和收藏会落到本地存档，桌面小组件跟着一起变。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var index by remember { mutableStateOf(RadioWidgetStore.stationIndex(context)) }
    var favorites by remember { mutableStateOf(RadioWidgetStore.favorites(context)) }
    val station = RadioWidgetStore.stations.getOrNull(index)
    val now = LocalTime.now()
    val currentProgram = RadioWidgetStore.currentProgram(station, now)

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("收音机") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                CardGroup(title = { Text("正在听") }) {
                    item(
                        headlineContent = {
                            Text(station?.let { "${it.name} ${it.frequency}" } ?: "还没有台")
                        },
                        supportingContent = {
                            Text(station?.tagline ?: "内置的台没读到，重开一次试试")
                        },
                        trailingContent = {
                            Text(
                                "播放",
                                modifier = Modifier.clickable {
                                    Toast.makeText(
                                        context,
                                        "播放还没接上，先把这个台留着",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        },
                    )
                    item(
                        overlineContent = { Text("现在这档") },
                        headlineContent = {
                            Text(
                                currentProgram?.let { "${it.time} ${it.title}" }
                                    ?: "这个点没有节目"
                            )
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text("四个台") }) {
                    RadioWidgetStore.stations.forEachIndexed { slot, radioStation ->
                        item(
                            onClick = {
                                index = RadioWidgetStore.select(context, slot)
                                RadioWidgetProvider.refresh(context)
                            },
                            leadingContent = {
                                Text(if (slot == index) "●" else "○")
                            },
                            headlineContent = { Text(radioStation.name) },
                            supportingContent = {
                                Text("${radioStation.frequency} · ${radioStation.tagline}")
                            },
                            trailingContent = {
                                Text(
                                    if (radioStation.id in favorites) "★" else "☆",
                                    modifier = Modifier.clickable {
                                        favorites = RadioWidgetStore.toggleFavorite(context, radioStation.id)
                                    },
                                )
                            },
                        )
                    }
                }
            }

            item {
                CardGroup(
                    title = {
                        Text("今日节目单${station?.let { " · ${it.name}" }.orEmpty()}")
                    },
                ) {
                    val programs = station?.programs.orEmpty()
                    if (programs.isEmpty()) {
                        item(headlineContent = { Text("今天没有节目单") })
                    } else {
                        val currentIndex =
                            station?.let { RadioWidgetStore.currentProgramIndex(it, now) } ?: -1
                        programs.forEachIndexed { slot, program ->
                            item(
                                overlineContent = { Text(program.time) },
                                headlineContent = { Text(program.title) },
                                trailingContent = {
                                    if (slot == currentIndex) Text("正在播")
                                },
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text("放到桌面") }) {
                    item(
                        headlineContent = { Text("长按桌面空白处") },
                        supportingContent = {
                            Text(
                                "选「小组件」→ 找到 Elowen → 把「收音机」拖到桌面。" +
                                    "四个旋钮点一下就换台，点中间打开这一页。"
                            )
                        },
                    )
                }
            }
        }
    }
}
