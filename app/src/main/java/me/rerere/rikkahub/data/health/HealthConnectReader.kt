/*
 * Emyth
 * 衍生自 RikkaHub (https://github.com/rikkahub/rikkahub)，原作者 RE
 * 本项目基于 GNU AGPL v3 开源，详见根目录 LICENSE 文件
 */

package me.rerere.rikkahub.data.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import me.rerere.rikkahub.data.gadgetbridge.DailySummary
import me.rerere.rikkahub.data.gadgetbridge.SleepSummary
import java.time.Duration
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Reads health data from Android's Health Connect (system "健康数据共享").
 *
 * Every record type is read independently according to the permissions actually
 * granted, so a partially granted set still lets the other cards show data.
 */
object HealthConnectReader {

    val READ_PERMISSIONS: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
    )

    fun isAvailable(context: Context): Boolean {
        return runCatching {
            HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        }.getOrDefault(false)
    }

    suspend fun grantedReadPermissions(context: Context): Set<String> {
        if (!isAvailable(context)) return emptySet()
        val granted = runCatching {
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
        }.getOrDefault(emptySet())
        return granted.intersect(READ_PERMISSIONS)
    }

    suspend fun read(context: Context): HealthSnapshot {
        val client = HealthConnectClient.getOrCreate(context)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val end = today.plusDays(1).atStartOfDay(zone).toLocalDateTime()
        val start30 = today.minusDays(29).atStartOfDay(zone).toLocalDateTime()
        val start7 = today.minusDays(6).atStartOfDay(zone).toLocalDateTime()
        val range30 = TimeRangeFilter.between(start30, end)
        val range7 = TimeRangeFilter.between(start7, end)

        val granted = client.permissionController.getGrantedPermissions()
        val canSteps = HealthPermission.getReadPermission(StepsRecord::class) in granted
        val canHeartRate = HealthPermission.getReadPermission(HeartRateRecord::class) in granted
        val canResting = HealthPermission.getReadPermission(RestingHeartRateRecord::class) in granted
        val canActiveCalories =
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted
        val canTotalCalories =
            HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class) in granted
        val canSleep = HealthPermission.getReadPermission(SleepSessionRecord::class) in granted
        val canOxygen = HealthPermission.getReadPermission(OxygenSaturationRecord::class) in granted

        val stepByDay = if (canSteps) {
            readAll<StepsRecord>(client, range30)
                .groupBy { it.startTime.atZone(zone).toLocalDate() }
                .mapValues { (_, records) -> records.sumOf { it.count }.toInt() }
        } else {
            emptyMap()
        }

        val heartRateByDay = if (canHeartRate) {
            aggregateDaily(
                client,
                range30,
                setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MIN, HeartRateRecord.BPM_MAX),
            ).associate { row ->
                row.startTime.toLocalDate() to HeartRateDay(
                    avg = row.result.intOf(HeartRateRecord.BPM_AVG),
                    min = row.result.intOf(HeartRateRecord.BPM_MIN),
                    max = row.result.intOf(HeartRateRecord.BPM_MAX),
                )
            }
        } else {
            emptyMap()
        }

        val restingByDay = if (canResting) {
            aggregateDaily(client, range30, setOf(RestingHeartRateRecord.BPM_AVG))
                .associate { it.startTime.toLocalDate() to it.result.intOf(RestingHeartRateRecord.BPM_AVG) }
        } else {
            emptyMap()
        }

        val activeCaloriesByDay = if (canActiveCalories) {
            readAll<ActiveCaloriesBurnedRecord>(client, range30)
                .groupBy { it.startTime.atZone(zone).toLocalDate() }
                .mapValues { (_, records) ->
                    records.sumOf { it.energy.inKilocalories }.roundToInt()
                }
        } else {
            emptyMap()
        }
        val totalCaloriesByDay = if (canTotalCalories) {
            aggregateDaily(client, range30, setOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL))
                .associate {
                    it.startTime.toLocalDate() to it.result.kcalOf(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
                }
        } else {
            emptyMap()
        }

        val oxygenRecords = if (canOxygen) {
            readAll<OxygenSaturationRecord>(client, range30)
        } else {
            emptyList()
        }
        val oxygenByDay = oxygenRecords
            .groupBy { it.time.atZone(zone).toLocalDate() }
            .mapValues { (_, records) ->
                records.map { it.percentage.value }.average().roundToInt()
            }

        val dailySummaries30 = (0L until 30L).map { offset ->
            val date = today.minusDays(29 - offset)
            val active = activeCaloriesByDay[date]
            val total = totalCaloriesByDay[date]
            DailySummary(
                timestamp = date.atStartOfDay(zone).toInstant().toEpochMilli(),
                date = date,
                steps = stepByDay[date] ?: 0,
                hrResting = restingByDay[date],
                hrMax = heartRateByDay[date]?.max,
                hrMin = heartRateByDay[date]?.min,
                hrAvg = heartRateByDay[date]?.avg,
                stressAvg = null,
                calories = active?.takeIf { it > 0 } ?: total ?: active,
                spo2Avg = oxygenByDay[date],
            )
        }

        val currentHeartRate = if (canHeartRate) {
            readAll<HeartRateRecord>(client, range7)
                .flatMap { it.samples }
                .maxByOrNull { it.time }
                ?.beatsPerMinute
                ?.toInt()
                ?.takeIf { it > 0 }
        } else {
            null
        }

        val sleepSummaries = if (canSleep) {
            val sessions = readAll<SleepSessionRecord>(client, range7)
            val kept = mutableListOf<SleepSessionRecord>()
            sessions
                .sortedWith(
                    compareByDescending<SleepSessionRecord> { record ->
                        when {
                            record.stages.any {
                                it.stage == SleepSessionRecord.STAGE_TYPE_DEEP ||
                                    it.stage == SleepSessionRecord.STAGE_TYPE_REM
                            } -> 2
                            record.stages.isNotEmpty() -> 1
                            else -> 0
                        }
                    }.thenByDescending { record ->
                        Duration.between(record.startTime, record.endTime).toMinutes()
                    }
                )
                .forEach { record ->
                    if (kept.none { keptSession ->
                            record.startTime < keptSession.endTime &&
                                keptSession.startTime < record.endTime
                        }
                    ) {
                        kept += record
                    }
                }
            kept.sortedByDescending { it.startTime }.map { record -> mapSleep(record) }
        } else {
            emptyList()
        }

        val todaySummary = dailySummaries30.firstOrNull { it.date == today }
            ?: dailySummaries30.lastOrNull()

        return HealthSnapshot(
            currentHeartRate = currentHeartRate,
            dailySummaries7 = dailySummaries30.takeLast(7),
            dailySummaries30 = dailySummaries30,
            sleepSummaries = sleepSummaries,
            latestSpo2 = oxygenRecords.maxByOrNull { it.time }?.percentage?.value?.roundToInt(),
            latestStress = null,
            todaySteps = todaySummary?.steps ?: 0,
            todayCalories = todaySummary?.calories,
        )
    }

    private suspend fun aggregateDaily(
        client: HealthConnectClient,
        timeRangeFilter: TimeRangeFilter,
        metrics: Set<AggregateMetric<*>>,
    ) = client.aggregateGroupByPeriod(
        AggregateGroupByPeriodRequest(
            metrics = metrics,
            timeRangeFilter = timeRangeFilter,
            timeRangeSlicer = Period.ofDays(1),
        )
    )

    private suspend inline fun <reified T : Record> readAll(
        client: HealthConnectClient,
        timeRangeFilter: TimeRangeFilter,
    ): List<T> {
        val records = mutableListOf<T>()
        var pageToken: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest<T>(
                    timeRangeFilter = timeRangeFilter,
                    ascendingOrder = true,
                    pageSize = 1000,
                    pageToken = pageToken,
                )
            )
            records += response.records
            pageToken = response.pageToken
        } while (pageToken != null)
        return records
    }

    private fun mapSleep(record: SleepSessionRecord): SleepSummary {
        var deep = 0
        var light = 0
        var rem = 0
        var awake = 0
        record.stages.forEach { stage ->
            val minutes = Duration.between(stage.startTime, stage.endTime)
                .toMinutes().toInt().coerceAtLeast(0)
            when (stage.stage) {
                SleepSessionRecord.STAGE_TYPE_DEEP -> deep += minutes
                SleepSessionRecord.STAGE_TYPE_LIGHT -> light += minutes
                SleepSessionRecord.STAGE_TYPE_REM -> rem += minutes
                SleepSessionRecord.STAGE_TYPE_AWAKE,
                SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> awake += minutes
            }
        }
        val totalMinutes = Duration.between(record.startTime, record.endTime)
            .toMinutes().toInt().coerceAtLeast(0)
        val onlyAwake = record.stages.isNotEmpty() && record.stages.all {
            it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE ||
                it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED
        }
        return SleepSummary(
            timestamp = record.startTime.toEpochMilli(),
            wakeupTime = record.endTime.toEpochMilli(),
            totalDuration = totalMinutes,
            deepSleep = deep,
            lightSleep = light,
            remSleep = rem,
            awakeDuration = awake,
            isAwake = onlyAwake,
        )
    }

    private fun AggregationResult.intOf(metric: AggregateMetric<Long>): Int? {
        return this[metric]?.toInt()
    }

    private fun AggregationResult.kcalOf(metric: AggregateMetric<Energy>): Int? {
        return this[metric]?.inKilocalories?.roundToInt()
    }

    private data class HeartRateDay(
        val avg: Int?,
        val min: Int?,
        val max: Int?,
    )
}
