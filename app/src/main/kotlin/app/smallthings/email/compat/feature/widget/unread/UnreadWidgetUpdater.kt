package app.smallthings.email.compat.feature.widget.unread

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class UnreadWidgetUpdater(
    private val context: Context,
    private val providerClass: Class<out BaseUnreadWidgetProvider>,
) {
    private val appWidgetManager = AppWidgetManager.getInstance(context)

    fun updateAll() {
        val thisWidget = ComponentName(context, providerClass)
        val widgetIds = appWidgetManager.getAppWidgetIds(thisWidget)

        if (widgetIds.isNotEmpty()) {
            updateWidgets(context, widgetIds)
        }
    }

    fun update(widgetId: Int) {
        updateWidgets(context, intArrayOf(widgetId))
    }

    private fun updateWidgets(context: Context, widgetIds: IntArray) {
        val updateIntent = Intent(context, providerClass)
        updateIntent.action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
        updateIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds)

        context.sendBroadcast(updateIntent)
    }
}
