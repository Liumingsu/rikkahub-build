/*
 * Emyth
 * 衍生自 RikkaHub (https://github.com/rikkahub/rikkahub)，原作者 RE
 * 本项目基于 GNU AGPL v3 开源，详见根目录 LICENSE 文件
 */

package me.rerere.rikkahub.ui.pages.health

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.gadgetbridge.HealthSource
import me.rerere.rikkahub.data.gadgetbridge.HealthUiState
import me.rerere.rikkahub.data.gadgetbridge.StepsRange
import me.rerere.rikkahub.data.health.HealthRepository

class HealthVM(
    application: Application,
    private val settingsStore: SettingsStore,
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val _state = MutableStateFlow(
        HealthUiState(selectedSource = HealthRepository.getSelectedSource(appContext))
    )
    val state = _state.asStateFlow()

    init {
        checkAndLoad()
    }

    fun checkAndLoad() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            val selected = _state.value.selectedSource
            try {
                val result = HealthRepository.load(appContext, selected)
                val data = result.data
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = result.error,
                        currentHeartRate = data.currentHeartRate,
                        dailySummaries7 = data.dailySummaries7,
                        dailySummaries30 = data.dailySummaries30,
                        sleepSummaries = data.sleepSummaries,
                        latestSpo2 = data.latestSpo2,
                        latestStress = data.latestStress,
                        todaySteps = data.todaySteps,
                        todayCalories = data.todayCalories,
                        selectedSource = result.selectedSource,
                        activeSource = result.activeSource,
                        healthConnectAvailable = result.healthConnectAvailable,
                        healthConnectGrantedCount = result.healthConnectGrantedCount,
                        healthConnectTotalCount = result.healthConnectTotalCount,
                        storagePermissionGranted = result.storagePermissionGranted,
                        gadgetbridgeDbExists = result.gadgetbridgeDbExists,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = "读取健康数据失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun setSource(source: HealthSource) {
        HealthRepository.setSelectedSource(appContext, source)
        _state.update { it.copy(selectedSource = source) }
        checkAndLoad()
    }

    fun setStepsRange(range: StepsRange) {
        _state.update { it.copy(stepsRange = range) }
    }

    fun openGadgetbridgeExportSettings() {
        try {
            val intent = Intent("nodomain.freeyourgadget.gadgetbridge.activity.SettingsActivity")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        } catch (_: Exception) {}
    }

    fun hasManageStoragePermission(): Boolean {
        return HealthRepository.hasStoragePermission(appContext)
    }

    fun requestStoragePermissionIntent(): Intent? {
        return HealthRepository.requestStoragePermissionIntent(appContext)
    }

    fun onPermissionResult(@Suppress("UNUSED_PARAMETER") granted: Boolean) {
        checkAndLoad()
    }

    fun onHealthConnectPermissionResult(@Suppress("UNUSED_PARAMETER") granted: Set<String>) {
        checkAndLoad()
    }
}
