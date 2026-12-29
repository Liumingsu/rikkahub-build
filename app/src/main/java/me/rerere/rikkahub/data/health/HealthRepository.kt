/*
 * Emyth
 * 衍生自 RikkaHub (https://github.com/rikkahub/rikkahub)，原作者 RE
 * 本项目基于 GNU AGPL v3 开源，详见根目录 LICENSE 文件
 */

package me.rerere.rikkahub.data.health

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.gadgetbridge.DailySummary
import me.rerere.rikkahub.data.gadgetbridge.GadgetbridgeReader
import me.rerere.rikkahub.data.gadgetbridge.HealthSource
import me.rerere.rikkahub.data.gadgetbridge.SleepSummary

data class HealthSnapshot(
    val currentHeartRate: Int? = null,
    val dailySummaries7: List<DailySummary> = emptyList(),
    val dailySummaries30: List<DailySummary> = emptyList(),
    val sleepSummaries: List<SleepSummary> = emptyList(),
    val latestSpo2: Int? = null,
    val latestStress: Int? = null,
    val todaySteps: Int = 0,
    val todayCalories: Int? = null,
)

data class HealthLoadResult(
    val selectedSource: HealthSource,
    val activeSource: HealthSource? = null,
    val data: HealthSnapshot = HealthSnapshot(),
    val healthConnectAvailable: Boolean = false,
    val healthConnectGrantedCount: Int = 0,
    val healthConnectTotalCount: Int = HealthConnectReader.READ_PERMISSIONS.size,
    val storagePermissionGranted: Boolean = false,
    val gadgetbridgeDbExists: Boolean = false,
    val error: String? = null,
)

object HealthRepository {

    private const val PREFS_NAME = "el_health"
    private const val KEY_SOURCE = "source"

    fun getSelectedSource(context: Context): HealthSource {
        val name = prefs(context).getString(KEY_SOURCE, HealthSource.AUTO.name)
        return HealthSource.entries.firstOrNull { it.name == name } ?: HealthSource.AUTO
    }

    fun setSelectedSource(context: Context, source: HealthSource) {
        prefs(context).edit().putString(KEY_SOURCE, source.name).apply()
    }

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requestStoragePermissionIntent(context: Context): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else {
            null
        }
    }

    suspend fun load(
        context: Context,
        selected: HealthSource = getSelectedSource(context),
        customPath: String = "",
    ): HealthLoadResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val healthConnectAvailable = HealthConnectReader.isAvailable(appContext)
        val grantedPermissions = if (healthConnectAvailable) {
            HealthConnectReader.grantedReadPermissions(appContext)
        } else {
            emptySet()
        }
        val storagePermissionGranted = hasStoragePermission(appContext)
        val gadgetbridgeDbExists = storagePermissionGranted && runCatching {
            GadgetbridgeReader.dbFileExists(customPath)
        }.getOrDefault(false)

        val activeSource = when (selected) {
            HealthSource.AUTO -> when {
                healthConnectAvailable && grantedPermissions.isNotEmpty() -> HealthSource.HEALTH_CONNECT
                gadgetbridgeDbExists -> HealthSource.GADGETBRIDGE
                else -> null
            }
            HealthSource.HEALTH_CONNECT -> {
                if (healthConnectAvailable && grantedPermissions.isNotEmpty()) {
                    HealthSource.HEALTH_CONNECT
                } else {
                    null
                }
            }
            HealthSource.GADGETBRIDGE -> {
                if (gadgetbridgeDbExists) HealthSource.GADGETBRIDGE else null
            }
        }

        var data = HealthSnapshot()
        var error: String? = null
        try {
            when (activeSource) {
                HealthSource.HEALTH_CONNECT -> data = HealthConnectReader.read(appContext)
                HealthSource.GADGETBRIDGE -> data = readGadgetbridge(customPath)
                else -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "读取${sourceLabel(activeSource)}数据失败：${e.message ?: e.javaClass.simpleName}"
        }

        HealthLoadResult(
            selectedSource = selected,
            activeSource = activeSource,
            data = data,
            healthConnectAvailable = healthConnectAvailable,
            healthConnectGrantedCount = grantedPermissions.size,
            healthConnectTotalCount = HealthConnectReader.READ_PERMISSIONS.size,
            storagePermissionGranted = storagePermissionGranted,
            gadgetbridgeDbExists = gadgetbridgeDbExists,
            error = error,
        )
    }

    private fun readGadgetbridge(customPath: String): HealthSnapshot {
        val latestActivity = GadgetbridgeReader.readLatestActivitySample(customPath)
        val dailySummaries7 = GadgetbridgeReader.readDailySummaries(7, customPath)
        val dailySummaries30 = GadgetbridgeReader.readDailySummaries(30, customPath)
        val sleepSummaries = GadgetbridgeReader.readSleepSummaries(7, customPath)
        val (spo2, stress) = GadgetbridgeReader.readLatestSpo2AndStress(customPath)
        val todaySummary = dailySummaries7.lastOrNull()
        return HealthSnapshot(
            currentHeartRate = latestActivity?.heartRate,
            dailySummaries7 = dailySummaries7,
            dailySummaries30 = dailySummaries30,
            sleepSummaries = sleepSummaries,
            latestSpo2 = spo2,
            latestStress = stress,
            todaySteps = todaySummary?.steps ?: 0,
            todayCalories = todaySummary?.calories,
        )
    }

    fun sourceLabel(source: HealthSource?): String = when (source) {
        HealthSource.AUTO -> "自动"
        HealthSource.HEALTH_CONNECT -> "Health Connect"
        HealthSource.GADGETBRIDGE -> "旧手环库"
        null -> "未连接"
    }

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
