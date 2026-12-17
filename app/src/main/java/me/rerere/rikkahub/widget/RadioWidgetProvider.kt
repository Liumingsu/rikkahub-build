package me.rerere.rikkahub.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import me.rerere.rikkahub.ACTION_OPEN_RADIO
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import java.time.LocalTime

/**
 * 桌面收音机小组件。
 *
 * 中间是表盘（台名 + 频率），四个角是四个旋钮，点哪个就切到哪个台，下面三行是今日节目单。
 * 点表盘或空白处打开 App 里的电台页。状态全在 [RadioWidgetStore] 里，旋钮点击只发一个广播回来。
 */
class RadioWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        appWidgetIds.forEach { id -> updateSafely(context, appWidgetManager, id) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        // 只做一套布局，尺寸变了重新画一遍就好
        updateSafely(context, appWidgetManager, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_SELECT_STATION) {
            val index = intent.getIntExtra(EXTRA_STATION_INDEX, -1)
            if (index >= 0) {
                RadioWidgetStore.select(context, index)
                refresh(context)
                return
            }
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val TAG = "RadioWidget"

        /** 旋钮点击的广播；只在本 App 内发，接收方不是 exported。 */
        const val ACTION_SELECT_STATION = "me.rerere.rikkahub.action.RADIO_SELECT_STATION"
        const val EXTRA_STATION_INDEX = "station_index"

        private const val REQUEST_OPEN = 4101
        private const val REQUEST_SELECT_BASE = 4200

        private val KNOB_IDS = intArrayOf(
            R.id.radio_knob_1,
            R.id.radio_knob_2,
            R.id.radio_knob_3,
            R.id.radio_knob_4,
        )
        private val PROGRAM_IDS = intArrayOf(
            R.id.radio_program_1,
            R.id.radio_program_2,
            R.id.radio_program_3,
        )

        private val COLOR_DIAL = 0xFFF6EAD2.toInt()
        private val COLOR_KNOB = 0xFFF1E3C8.toInt()
        private val COLOR_KNOB_SELECTED = 0xFF241A10.toInt()
        private val COLOR_PROGRAM = 0xFFC9B49A.toInt()
        private val COLOR_PROGRAM_NOW = 0xFFE8C88C.toInt()

        /** 让桌面上的所有收音机重画一遍；一个都没放的时候什么也不做。 */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RadioWidgetProvider::class.java))
            ids.forEach { id -> updateSafely(context, manager, id) }
        }

        private fun updateSafely(context: Context, manager: AppWidgetManager, id: Int) {
            runCatching {
                manager.updateAppWidget(id, buildViews(context))
            }.onFailure {
                Log.w(TAG, "收音机小组件没画出来", it)
            }
        }

        /** 画一张小组件；所有文案都在这里定，布局里只是占位。 */
        fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.radio_widget)
            val index = RadioWidgetStore.stationIndex(context)
            val station = RadioWidgetStore.station(context)

            renderKnobs(context, views, index)
            renderPrograms(views, station)
            views.setOnClickPendingIntent(R.id.radio_widget_root, openAppIntent(context))
            views.setOnClickPendingIntent(R.id.radio_dial, openAppIntent(context))
            views.setContentDescription(
                R.id.radio_dial,
                station?.let { "${it.name} ${it.frequency}" } ?: "收音机",
            )
            return views
        }

        private fun renderKnobs(context: Context, views: RemoteViews, selectedIndex: Int) {
            KNOB_IDS.forEachIndexed { slot, viewId ->
                val knobStation = RadioWidgetStore.stations.getOrNull(slot)
                if (knobStation == null) {
                    // 台不到四个时，多出来的旋钮留白，点了也不做事
                    views.setTextViewText(viewId, "")
                    return@forEachIndexed
                }
                val selected = slot == selectedIndex
                views.setInt(
                    viewId,
                    "setBackgroundResource",
                    if (selected) R.drawable.radio_widget_knob_on
                    else R.drawable.radio_widget_knob_off,
                )
                views.setTextViewText(
                    viewId,
                    if (selected) "●${knobStation.frequency}" else knobStation.frequency,
                )
                views.setTextColor(viewId, if (selected) COLOR_KNOB_SELECTED else COLOR_KNOB)
                views.setContentDescription(viewId, "${knobStation.name} ${knobStation.frequency}")
                views.setOnClickPendingIntent(viewId, selectStationIntent(context, slot))
            }
        }

        private fun renderPrograms(views: RemoteViews, station: RadioStation?) {
            if (station == null) {
                views.setTextViewText(R.id.radio_dial, "没有台")
                views.setTextColor(R.id.radio_dial, COLOR_DIAL)
                PROGRAM_IDS.drop(1).forEach { viewId -> views.setTextViewText(viewId, "") }
                views.setTextViewText(R.id.radio_program_1, "先打开 App 选一个台")
                views.setTextColor(R.id.radio_program_1, COLOR_PROGRAM)
                return
            }

            views.setTextViewText(R.id.radio_dial, "${station.name}\n${station.frequency}")
            views.setTextColor(R.id.radio_dial, COLOR_DIAL)

            val current = RadioWidgetStore.currentProgramIndex(station, LocalTime.now())
            PROGRAM_IDS.forEachIndexed { row, viewId ->
                val program = station.programs.getOrNull(row)
                if (program == null) {
                    views.setTextViewText(viewId, "")
                    return@forEachIndexed
                }
                val isCurrent = row == current
                views.setTextViewText(
                    viewId,
                    "${if (isCurrent) "▪" else "·"} ${program.time}  ${program.title}",
                )
                views.setTextColor(viewId, if (isCurrent) COLOR_PROGRAM_NOW else COLOR_PROGRAM)
                views.setContentDescription(
                    viewId,
                    "${program.time} ${program.title}${if (isCurrent) "，正在播" else ""}",
                )
            }
        }

        private fun openAppIntent(context: Context): PendingIntent {
            val intent = Intent(context, RouteActivity::class.java).apply {
                action = ACTION_OPEN_RADIO
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                REQUEST_OPEN,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun selectStationIntent(context: Context, index: Int): PendingIntent {
            val intent = Intent(context, RadioWidgetProvider::class.java).apply {
                action = ACTION_SELECT_STATION
                putExtra(EXTRA_STATION_INDEX, index)
            }
            return PendingIntent.getBroadcast(
                context,
                REQUEST_SELECT_BASE + index,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
