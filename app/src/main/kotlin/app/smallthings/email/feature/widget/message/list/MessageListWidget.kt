package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.android.R

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import androidx.core.app.PendingIntentCompat
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.feature.search.legacy.SearchAccount.Companion.createUnifiedInboxSearch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

internal class MessageListWidget : KoinComponent {
    private val coreResourceProvider: CoreResourceProvider by inject()

    @Suppress("DEPRECATION")
    fun update(context: Context, manager: AppWidgetManager, widgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.native_message_widget)
        MessageListWidgetPalette(context).bindWidget(views)
        val service = Intent(context, MessageListWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            data = Uri.Builder().scheme("email-widget").authority(context.packageName)
                .appendPath(widgetId.toString()).build()
        }
        views.setRemoteAdapter(R.id.native_message_widget_list, service)
        views.setEmptyView(R.id.native_message_widget_list, R.id.native_message_widget_empty)
        views.setTextViewText(
            R.id.native_message_widget_title,
            context.getString(R.string.message_list_glance_widget_inbox_title),
        )
        views.setContentDescription(
            R.id.native_message_widget_compose,
            context.getString(R.string.message_list_glance_widget_compose_action),
        )
        val search = createUnifiedInboxSearch(
            title = coreResourceProvider.unifiedInboxTitle(),
            detail = coreResourceProvider.unifiedInboxDetail(),
        ).relatedSearch
        val openInbox = MessageHomeActivity.intentDisplaySearch(
            context = context,
            search = search,
            noThreading = true,
            newTask = true,
            clearTop = true,
        )
        views.setOnClickPendingIntent(
            R.id.native_message_widget_header,
            activityPendingIntent(context, widgetId, openInbox, mutable = false),
        )
        val compose = Intent(context, MessageCompose::class.java).apply {
            action = MessageCompose.ACTION_COMPOSE
        }
        views.setOnClickPendingIntent(
            R.id.native_message_widget_compose,
            activityPendingIntent(context, widgetId, compose, mutable = false),
        )
        val openMessage = MessageHomeActivity.actionDisplayMessageTemplateIntent(
            context,
            openInUnifiedInbox = true,
            messageViewOnly = true,
        )
        views.setPendingIntentTemplate(
            R.id.native_message_widget_list,
            activityPendingIntent(context, -widgetId - 1, openMessage, mutable = true),
        )
        manager.updateAppWidget(widgetId, views)
        // The service loads messages on its binder worker, never on the broadcast/main thread.
        manager.notifyAppWidgetViewDataChanged(widgetId, R.id.native_message_widget_list)
    }

    private fun activityPendingIntent(
        context: Context,
        requestCode: Int,
        intent: Intent,
        mutable: Boolean,
    ): PendingIntent = checkNotNull(
        PendingIntentCompat.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT, mutable),
    )
}
