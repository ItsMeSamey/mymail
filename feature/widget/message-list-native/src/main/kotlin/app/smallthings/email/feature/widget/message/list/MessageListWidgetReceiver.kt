package app.smallthings.email.feature.widget.message.list

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * Retains the installed widget's receiver identity while rendering using platform RemoteViews.
 */
class MessageListWidgetReceiver : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val widget = MessageListWidget()
        appWidgetIds.forEach { id -> widget.update(context, appWidgetManager, id) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        MessageListWidget().update(context, appWidgetManager, appWidgetId)
    }
}
