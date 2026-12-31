package me.rerere.rikkahub.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity

/**
 * 桌面「先生」小组件。
 *
 * 上面是先生的头像（和宠物页同一张图），下面一行名字；点一下打开 App 的聊天页。
 * 没有要定时刷新的状态，和收音机小组件一样走 updatePeriodMillis / onUpdate 机制。
 */
class PetWidgetProvider : AppWidgetProvider() {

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

    companion object {
        private const val TAG = "PetWidget"

        private const val REQUEST_OPEN = 4301

        /** 让桌面上的所有「先生」重画一遍；一个都没放的时候什么也不做。 */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PetWidgetProvider::class.java))
            ids.forEach { id -> updateSafely(context, manager, id) }
        }

        private fun updateSafely(context: Context, manager: AppWidgetManager, id: Int) {
            runCatching {
                manager.updateAppWidget(id, buildViews(context))
            }.onFailure {
                Log.w(TAG, "先生小组件没画出来", it)
            }
        }

        /** 画一张小组件：头像用先生那张图，整块都能点。 */
        fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.pet_widget)
            views.setImageViewResource(R.id.pet_widget_avatar, R.drawable.pet_tuanzi)
            val open = openAppIntent(context)
            views.setOnClickPendingIntent(R.id.pet_widget_root, open)
            views.setOnClickPendingIntent(R.id.pet_widget_avatar, open)
            views.setOnClickPendingIntent(R.id.pet_widget_label, open)
            views.setContentDescription(R.id.pet_widget_root, "先生，点我聊天")
            return views
        }

        private fun openAppIntent(context: Context): PendingIntent {
            // 脚本没带 action，RouteActivity 默认落在聊天起始页（和点桌面图标一样）
            val intent = Intent(context, RouteActivity::class.java).apply {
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
    }
}
