package me.rerere.rikkahub.ui.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.theme.RikkahubTheme

/**
 * Shown by Health Connect before it asks for health permissions (and when the
 * user opens Settings → Health Connect → app permissions). Health Connect
 * refuses to show the permission dialog at all if the app has no activity
 * handling androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE.
 */
class HealthConnectRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RikkahubTheme {
                HealthConnectRationaleScreen(onClose = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HealthConnectRationaleScreen(onClose: () -> Unit) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(title = { Text("健康数据使用说明") })
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "小机只会在你授权后，通过系统的健康数据共享读取步数、心率、静息心率、睡眠、血氧和热量，用来显示健康概览，并在你让先生读取健康数据时提供健康摘要。",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "这些数据不会上传到小机自己的服务器，也不会用于广告或分享给第三方。对话中的健康摘要会发送给你当前配置的模型服务；你可以随时在系统的「健康数据共享」中撤回授权，撤回后小机会继续使用旧手环本地的数据。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("知道了")
            }
        }
    }
}
