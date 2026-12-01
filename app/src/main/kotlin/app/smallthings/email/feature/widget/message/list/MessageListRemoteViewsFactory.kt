package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.os.Binder
import android.widget.RemoteViews
import android.widget.RemoteViewsService.RemoteViewsFactory
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.search.legacy.SearchAccount.Companion.createUnifiedInboxSearch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

internal class MessageListRemoteViewsFactory(
    private val context: Context,
) : RemoteViewsFactory, KoinComponent {
    private val loader: MessageListLoader by inject()
    private val resources: CoreResourceProvider by inject()
    private val settings: GeneralSettingsManager by inject()

    @Volatile
    private var palette = MessageListWidgetPalette(context)

    @Volatile
    private var messages: List<MessageListItem> = emptyList()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val token = Binder.clearCallingIdentity()
        try {
            palette = MessageListWidgetPalette(context)
            val search = createUnifiedInboxSearch(
                title = resources.unifiedInboxTitle(),
                detail = resources.unifiedInboxDetail(),
            ).relatedSearch
            val config = MessageListConfig(
                search = search,
                showingThreadedList = settings.getConfig().display.inboxSettings.isThreadedViewEnabled,
                sortType = SortType.SORT_DATE,
                sortAscending = false,
                sortDateAscending = false,
            )
            messages = loader.getMessageList(config).take(MESSAGE_COUNT)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun onDestroy() {
        messages = emptyList()
    }

    override fun getCount(): Int = messages.size

    override fun getViewAt(position: Int): RemoteViews? {
        val item = messages.getOrNull(position) ?: return null
        return RemoteViews(context.packageName, R.layout.native_message_widget_item).apply {
            palette.bindItem(this)
            setTextViewText(R.id.native_message_widget_subject, item.subject)
            setTextViewText(R.id.native_message_widget_sender, item.displayName)
            setTextViewText(R.id.native_message_widget_date, item.displayDate)
            setTextViewText(R.id.native_message_widget_preview, item.preview)
            setTextViewText(R.id.native_message_widget_thread_count, item.threadCount.toString())
            setInt(R.id.native_message_widget_account_color, "setBackgroundColor", item.accountColor)
            setOnClickFillInIntent(
                R.id.native_message_widget_item,
                MessageHomeActivity.actionDisplayMessageTemplateFillIntent(item.messageReference),
            )
        }
    }

    override fun getLoadingView(): RemoteViews =
        RemoteViews(context.packageName, R.layout.native_message_widget_loading).apply {
            palette.bindLoading(this)
        }

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = messages.getOrNull(position)?.uniqueId ?: position.toLong()

    override fun hasStableIds(): Boolean = true

    private companion object {
        const val MESSAGE_COUNT = 100
    }
}
