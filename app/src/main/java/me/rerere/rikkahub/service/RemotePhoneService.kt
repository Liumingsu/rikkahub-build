package me.rerere.rikkahub.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.remote.RemotePhoneManager
import org.koin.android.ext.android.inject

private const val TAG = "RemotePhoneService"

class RemotePhoneService : Service() {

    companion object {
        const val ACTION_START = "me.rerere.rikkahub.action.REMOTE_PHONE_START"
        const val ACTION_STOP = "me.rerere.rikkahub.action.REMOTE_PHONE_STOP"
        const val NOTIFICATION_ID = 2002
        private const val CHANNEL_ID = "remote_phone_server"
    }

    private val manager: RemotePhoneManager by inject()
    private val settingsStore: SettingsStore by inject()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        when (intent?.action) {
            ACTION_STOP -> {
                manager.stop()
                serviceScope.launch {
                    settingsStore.update { it.copy(remotePhoneEnabled = false) }
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!startForegroundCompat()) {
            stopSelf()
            return START_NOT_STICKY
        }
        serviceScope.launch {
            runCatching {
                settingsStore.awaitLoaded()
                manager.ensureRunning()
            }.onFailure { Log.e(TAG, "remote phone service start failed", it) }
        }
        startObservingState()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun startObservingState() {
        if (stateJob != null) return
        stateJob = serviceScope.launch {
            manager.state.collect { state ->
                updateNotification(
                    if (state.isRunning) {
                        val addr = state.addresses.firstOrNull() ?: "端口 ${state.port}"
                        buildNotification("运行中 · $addr")
                    } else {
                        buildNotification(state.error ?: "正在启动…")
                    }
                )
            }
        }
    }

    private fun startForegroundCompat(): Boolean = try {
        val notification = buildNotification("正在启动…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Failed to start foreground service", e)
        false
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "备用手机·被控端",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "让另一台手机上的 Elowen 通过 Wi-Fi 操作这台手机" },
        )
    }

    private fun updateNotification(notification: Notification) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun buildNotification(text: String): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        val stopIntent = Intent(this, RemotePhoneService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle("备用手机·被控端")
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "停止", stopPendingIntent)
            .build()
    }
}
