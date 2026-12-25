package app.smallthings.email.compat.feature.widget.message.list

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.app.PendingIntentCompat
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.search.legacy.SearchAccount.Companion.createUnifiedInboxSearch
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.MessageHomeActivity.Companion.intentDisplaySearch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.dsl.module

val messageListWidgetModule = module {
    factory {
        MessageListLoader(
            accountManager = get(),
            messageListRepository = get(),
            messageHelper = get(),
            outboxFolderManager = get(),
        )
    }
}

abstract class BaseMessageListWidgetProvider : AppWidgetProvider(), KoinComponent {
    private val messageListWidgetManager: MessageListWidgetManager by inject()
    private val coreResourceProvider: CoreResourceProvider by inject()

    protected open val maxRows: Int = Int.MAX_VALUE

    override fun onEnabled(context: Context) {
        messageListWidgetManager.onWidgetAdded()
    }

    override fun onDisabled(context: Context) {
        messageListWidgetManager.onWidgetRemoved()
    }

    @Suppress("DEPRECATION")
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.listView)
    }

    @Suppress("DEPRECATION")
    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        updateAppWidget(context, appWidgetManager, appWidgetId)
        appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.listView)
    }

    private fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.message_list_widget_layout)
        views.bindMessageListWidgetHeader(context.messageListWidgetPalette())

        views.setTextViewText(R.id.folder, context.getString(R.string.message_list_widget_inbox_title))

        val intent = Intent(context, MessageListWidgetService::class.java).apply {
            data = Uri.Builder().scheme("email-widget").authority(context.packageName)
                .appendPath(appWidgetId.toString()).build()
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            putExtra(MessageListWidgetService.EXTRA_MAX_ROWS, maxRows)
        }
        views.setRemoteAdapter(R.id.listView, intent)
        views.setEmptyView(R.id.listView, R.id.message_list_widget_empty)

        val viewAction = viewActionTemplatePendingIntent(context, appWidgetId)
        views.setPendingIntentTemplate(R.id.listView, viewAction)

        val composeAction = composeActionPendingIntent(context, appWidgetId)
        views.setOnClickPendingIntent(R.id.new_message, composeAction)

        val headerClickAction = viewUnifiedFoldersPendingIntent(context, appWidgetId)
        views.setOnClickPendingIntent(R.id.top_controls, headerClickAction)

        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    private fun viewActionTemplatePendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = MessageHomeActivity.actionDisplayMessageTemplateIntent(
            context,
            openInUnifiedInbox = true,
            messageViewOnly = true,
        )
        return createActivityPendingIntent(context, requestCode = -appWidgetId - 1, intent, isMutable = true)
    }

    private fun viewUnifiedFoldersPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val unifiedFoldersSearch = createUnifiedInboxSearch(
            title = coreResourceProvider.unifiedInboxTitle(),
            detail = coreResourceProvider.unifiedInboxDetail(),
        )
        val intent = intentDisplaySearch(
            context = context,
            search = unifiedFoldersSearch.relatedSearch,
            noThreading = true,
            newTask = true,
            clearTop = true,
        )
        return createActivityPendingIntent(context, requestCode = appWidgetId, intent, isMutable = false)
    }

    private fun composeActionPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, MessageCompose::class.java).apply {
            action = MessageCompose.ACTION_COMPOSE
        }
        return createActivityPendingIntent(context, requestCode = appWidgetId, intent, isMutable = false)
    }

    private fun createActivityPendingIntent(
        context: Context,
        requestCode: Int,
        intent: Intent,
        isMutable: Boolean,
    ): PendingIntent {
        // Only returns null when using FLAG_NO_CREATE
        return checkNotNull(
            PendingIntentCompat.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT, isMutable),
        ) {
            "Failed to create activity PendingIntent"
        }
    }
}

internal data class MessageListItem(
    val displayName: String,
    val displayDate: String,
    val subject: String,
    val preview: String,
    val isRead: Boolean,
    val hasAttachments: Boolean,
    val threadCount: Int,
    val accountColor: Int,
    val messageReference: MessageReference,
    val uniqueId: Long,

    val sortMessageDate: Long,
    val sortDatabaseId: Long,
)

open class MessageListWidgetService : RemoteViewsService() {
    protected open val defaultMaxRows: Int = Int.MAX_VALUE

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        MessageListRemoteViewFactory(applicationContext, intent.getIntExtra(EXTRA_MAX_ROWS, defaultMaxRows))

    internal companion object {
        const val EXTRA_MAX_ROWS = "app.smallthings.email.widget.MAX_ROWS"
        const val SECONDARY_MAX_ROWS = 100
    }
}
