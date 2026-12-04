package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.graphics.Typeface
import android.os.Binder
import android.text.SpannableString
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService.RemoteViewsFactory
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.search.legacy.SearchAccount
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.smallthingz.ui.NativeSemanticPalette

@Suppress("TooManyFunctions")
internal class MessageListRemoteViewFactory(
    private val context: Context,
    private val maxRows: Int = Int.MAX_VALUE,
) : RemoteViewsFactory, KoinComponent {
    private val messageListLoader: MessageListLoader by inject()
    private val coreResourceProvider: CoreResourceProvider by inject()
    private val generalSettingsManager: GeneralSettingsManager by inject()

    private data class Rows(
        val items: List<MessageListItem>,
        val senderAboveSubject: Boolean,
        val colors: NativeSemanticPalette,
    )

    @Volatile
    private var rows = Rows(emptyList(), senderAboveSubject = false, colors = context.messageListWidgetPalette())

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val token = Binder.clearCallingIdentity()
        try {
            val search = SearchAccount.createUnifiedInboxSearch(
                title = coreResourceProvider.unifiedInboxTitle(),
                detail = coreResourceProvider.unifiedInboxDetail(),
            ).relatedSearch
            val settings = generalSettingsManager.getConfig().display.inboxSettings
            val config = MessageListConfig(
                search = search,
                showingThreadedList = settings.isThreadedViewEnabled,
                sortType = SortType.SORT_DATE,
                sortAscending = false,
                sortDateAscending = false,
            )
            val messages = messageListLoader.getMessageList(config)
            rows = Rows(
                items = if (messages.size > maxRows) messages.take(maxRows) else messages,
                senderAboveSubject = settings.isMessageListSenderAboveSubject,
                colors = context.messageListWidgetPalette(),
            )
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun onDestroy() {
        rows = rows.copy(items = emptyList())
    }

    override fun getCount(): Int = rows.items.size

    override fun getViewAt(position: Int): RemoteViews? {
        val current = rows
        val item = current.items.getOrNull(position) ?: return null
        val remoteView = RemoteViews(context.packageName, R.layout.message_list_widget_list_item)

        val displayName = if (item.isRead) item.displayName else bold(item.displayName)
        val subject = if (item.isRead) item.subject else bold(item.subject)

        if (current.senderAboveSubject) {
            remoteView.setTextViewText(R.id.sender, displayName)
            remoteView.setTextViewText(R.id.mail_subject, subject)
        } else {
            remoteView.setTextViewText(R.id.sender, subject)
            remoteView.setTextViewText(R.id.mail_subject, displayName)
        }

        remoteView.setTextViewText(R.id.mail_date, item.displayDate)
        remoteView.setTextViewText(R.id.mail_preview, item.preview)

        if (item.threadCount > 1) {
            remoteView.setTextViewText(R.id.thread_count, item.threadCount.toString())
            remoteView.setInt(R.id.thread_count, "setVisibility", View.VISIBLE)
        } else {
            remoteView.setInt(R.id.thread_count, "setVisibility", View.GONE)
        }

        remoteView.bindMessageListWidgetRow(current.colors, item.isRead)

        if (item.hasAttachments) {
            remoteView.setInt(R.id.attachment, "setVisibility", View.VISIBLE)
        } else {
            remoteView.setInt(R.id.attachment, "setVisibility", View.GONE)
        }

        val intent = MessageHomeActivity.actionDisplayMessageTemplateFillIntent(item.messageReference)
        remoteView.setOnClickFillInIntent(R.id.mail_list_item, intent)

        remoteView.setInt(R.id.chip, "setBackgroundColor", item.accountColor)

        return remoteView
    }

    override fun getLoadingView(): RemoteViews {
        return RemoteViews(context.packageName, R.layout.message_list_widget_list_item_loading).apply {
            val loadingColors = context.messageListWidgetPalette()
            setTextColor(R.id.loadingText, loadingColors.onSurfaceVariant)
            setInt(R.id.loadingText, "setBackgroundColor", loadingColors.surface)
            // Set the text here instead of in the layout so the app language override is used
            setTextViewText(R.id.loadingText, context.getString(R.string.message_list_widget_list_item_loading))
        }
    }

    override fun getViewTypeCount(): Int = 2

    override fun getItemId(position: Int): Long = rows.items.getOrNull(position)?.uniqueId ?: position.toLong()

    override fun hasStableIds(): Boolean = true

    private fun bold(text: String): CharSequence {
        return SpannableString(text).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, text.length, 0)
        }
    }
}
