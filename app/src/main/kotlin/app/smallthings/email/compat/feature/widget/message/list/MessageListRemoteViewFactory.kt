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
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.search.legacy.SearchAccount
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.legacy.ui.messagelist.item.InboxRow as Row
import app.smallthings.email.legacy.ui.messagelist.item.hasRowRole
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowProjection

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
            rows = Rows(
                items = messageListLoader.getMessageList(search, settings.isThreadedViewEnabled, maxRows),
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
        return item.toWidgetRemoteViews(context, current.colors, current.senderAboveSubject)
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
}

// Each launcher bind thread owns its row state.
private val widgetRows = ThreadLocal.withInitial(::inboxRowProjection)

internal fun widgetRowPlan(senderAboveSubject: Boolean, isRead: Boolean, hasAttachments: Boolean,
                          threadCount: Int, hasSubject: Boolean): Long {
    var flags = Row.GROUPED // Widget rows support a thread count even when the app's Inbox is flat.
    if (senderAboveSubject) flags = flags or Row.SENDER_FIRST
    if (isRead) flags = flags or Row.READ
    if (hasAttachments) flags = flags or Row.ATTACHMENTS
    if (hasSubject) flags = flags or Row.HAS_SUBJECT
    return widgetRows.get()!!.project(flags, threadCount, 0)
}

internal fun MessageListItem.toWidgetRemoteViews(
    context: Context,
    colors: NativeSemanticPalette,
    senderAboveSubject: Boolean,
): RemoteViews {
    val row = widgetRowPlan(senderAboveSubject, isRead, hasAttachments, threadCount, subject.isNotEmpty())
    val unread = row.hasRowRole(Row.BOLD)
    val senderFirst = row.hasRowRole(Row.SENDER_TITLE)
    val showCount = row.hasRowRole(Row.THREAD_COUNT)
    val senderText = if (unread) bold(displayName) else displayName
    val displaySubject = if (row.hasRowRole(Row.NO_SUBJECT)) context.getString(R.string.general_no_subject) else subject
    val subjectText = if (unread) bold(displaySubject) else displaySubject

    return RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
        setTextViewText(R.id.sender, if (senderFirst) senderText else subjectText)
        setTextViewText(R.id.mail_subject, if (senderFirst) subjectText else senderText)
        setTextViewText(R.id.mail_date, displayDate)
        setTextViewText(R.id.mail_preview, preview)
        if (showCount) setTextViewText(R.id.thread_count, threadCount.toString())
        setViewVisibility(R.id.thread_count, if (showCount) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.attachment, if (row.hasRowRole(Row.ATTACHMENT)) View.VISIBLE else View.GONE)
        bindMessageListWidgetRow(colors, unread)
        val intent = MessageHomeActivity.actionDisplayMessageTemplateFillIntent(messageReference)
        setOnClickFillInIntent(R.id.mail_list_item, intent)
        setInt(R.id.chip, "setBackgroundColor", accountColor)
    }
}

private fun bold(text: String): CharSequence = SpannableString(text).apply {
    setSpan(StyleSpan(Typeface.BOLD), 0, text.length, 0)
}
