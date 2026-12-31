package me.rerere.rikkahub.ui.pages.rolephone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.data.rolephone.RoleCallDirection
import me.rerere.rikkahub.data.rolephone.RolePhoneCall
import me.rerere.rikkahub.data.rolephone.RolePhoneContent

/** 通话记录：由先生通过 role_phone 工具更新，按日期分组。 */
@Composable
fun RolePhoneCallsPage(
    content: RolePhoneContent,
    onBack: () -> Unit,
) {
    val groups = remember(content.calls) {
        content.calls
            .groupBy { call -> call.dateLabel.ifBlank { "更早" } }
            .toList()
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        RolePhoneTopBar(title = "通话记录", onBack = onBack)
        if (content.calls.isEmpty()) {
            RolePhoneEmptyState("还没有通话记录")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        text = "共 ${content.calls.size} 条 · 由先生更新",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                groups.forEach { (dateLabel, calls) ->
                    item {
                        Text(
                            text = dateLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                    }
                    items(calls) { call ->
                        RolePhoneCallRow(call = call)
                    }
                }
            }
        }
    }
}

@Composable
private fun RolePhoneCallRow(call: RolePhoneCall) {
    val scheme = MaterialTheme.colorScheme
    val missed = call.direction == RoleCallDirection.Missed
    val icon: ImageVector = when (call.direction) {
        RoleCallDirection.Incoming -> HugeIcons.ArrowDown01
        RoleCallDirection.Outgoing -> HugeIcons.ArrowUp01
        RoleCallDirection.Missed -> HugeIcons.Cancel01
    }
    val tint = when (call.direction) {
        RoleCallDirection.Incoming -> scheme.primary
        RoleCallDirection.Outgoing -> scheme.tertiary
        RoleCallDirection.Missed -> scheme.error
    }
    val directionLabel = when (call.direction) {
        RoleCallDirection.Incoming -> "来电"
        RoleCallDirection.Outgoing -> "去电"
        RoleCallDirection.Missed -> "未接听"
    }
    val detail = when {
        missed -> "未接听"
        call.duration.isBlank() -> directionLabel
        else -> "$directionLabel · ${call.duration}"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = directionLabel,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = call.name.ifBlank { "未知号码" },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = call.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = if (missed) scheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (call.note.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = call.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
