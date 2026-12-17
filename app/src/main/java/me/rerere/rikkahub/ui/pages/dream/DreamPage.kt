package me.rerere.rikkahub.ui.pages.dream

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.rikkahub.data.dream.DreamStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors

private fun formatDreamTime(at: Long): String {
    val dt = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = dt.toLocalDate()
    val dayText = when (day) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> "%d 月 %d 日".format(dt.monthValue, dt.dayOfMonth)
    }
    return "$dayText %02d:%02d".format(dt.hour, dt.minute)
}

private fun thoughtByline(author: String): String = if (author == "ai") "他记的" else "我记的"

private fun dreamByline(from: String): String = if (from == "ai") "他写的" else "我记的"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DreamPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember { mutableStateOf(DreamStore.load(context)) }
    var tab by remember { mutableStateOf(0) } // 0 念头，1 梦
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }

    val thoughts = state.thoughts.reversed()
    val dreams = state.dreams.reversed()
    val shownCount = if (tab == 0) thoughts.size else dreams.size

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("念头池") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = {
                draft = ""
                adding = true
            }) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    if (tab == 0) " 记一条念头" else " 记一个梦",
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                listOf("念头 ${thoughts.size}", "梦 ${dreams.size}")
                    .forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = tab == index,
                            onClick = { tab = index },
                            shape = SegmentedButtonDefaults.itemShape(index, 2),
                        ) { Text(label) }
                    }
            }

            if (shownCount == 0) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (tab == 0) {
                            "念头池还是空的。想到什么，随手记一句吧。"
                        } else {
                            "还没有梦。可以让他写一个，或者你自己记下来。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shownCount) { i ->
                        if (tab == 0) {
                            val thought = thoughts[i]
                            DreamEntryCard(
                                text = thought.text,
                                time = thought.at,
                                byline = thoughtByline(thought.author),
                            )
                        } else {
                            val dream = dreams[i]
                            DreamEntryCard(
                                text = dream.text,
                                time = dream.at,
                                byline = dreamByline(dream.from),
                            )
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(if (tab == 0) "记一条念头" else "记一个梦") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(if (tab == 0) "一句念头" else "一个梦") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    maxLines = 6,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val t = draft.trim()
                        if (t.isNotEmpty()) {
                            if (tab == 0) {
                                DreamStore.addThought(context, t, author = "her")
                            } else {
                                DreamStore.addDream(context, t, from = "her")
                            }
                            state = DreamStore.load(context)
                        }
                        adding = false
                    },
                    enabled = draft.isNotBlank(),
                ) { Text(if (tab == 0) "记下" else "写进去") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("算了") } },
        )
    }
}

@Composable
private fun DreamEntryCard(
    text: String,
    time: Long,
    byline: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    formatDreamTime(time),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    byline,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
