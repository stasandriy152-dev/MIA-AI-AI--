package com.mia.ai.assistant

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.mia.ai.MainActivity
import com.mia.ai.R

/** Home screen widget: tap it to open Sofia and start talking right away. */
class SofiaWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val talk = PendingIntent.getActivity(
            context, 7,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_START_LIVE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val views = RemoteViews(context.packageName, R.layout.widget_sofia).apply {
            setOnClickPendingIntent(R.id.widget_root, talk)
            setOnClickPendingIntent(R.id.widget_talk, talk)
        }
        ids.forEach { manager.updateAppWidget(it, views) }
    }
}
