package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.ui.UIAvatar

/**
 * 来电页：浅色卡片、头像、一句邀请语、暂不 / 接听。
 */
@Composable
fun IncomingCallOverlay(
    callerName: String,
    reason: String,
    avatar: Avatar? = null,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "ring")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )

    Surface(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFEAF1F8))
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(Color(0xFFF4F8FC))
                    .padding(horizontal = 20.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .scale(pulse),
                ) {
                    if (avatar != null) {
                        UIAvatar(
                            name = callerName,
                            value = avatar,
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFDCE7F2)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                callerName.take(1).ifBlank { "先" },
                                style = MaterialTheme.typography.headlineMedium,
                                color = Color(0xFF3B4A5A),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    callerName.ifBlank { "先生" },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color(0xFF2C3A48),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "邀你语音通话",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF6B7B8C),
                )
                if (reason.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "「$reason」",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFF3B4A5A),
                        textAlign = TextAlign.Center,
                    )
                }

                Spacer(Modifier.height(28.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable { onDecline() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✕", style = MaterialTheme.typography.headlineSmall, color = Color(0xFF7A8998))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("暂不", style = MaterialTheme.typography.labelMedium, color = Color(0xFF6B7B8C))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF4C8DF6))
                                .clickable { onAnswer() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("📞", style = MaterialTheme.typography.headlineSmall)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("接听", style = MaterialTheme.typography.labelMedium, color = Color(0xFF4C8DF6))
                    }
                }
            }
        }
    }
}
