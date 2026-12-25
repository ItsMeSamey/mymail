package app.smallthings.email.legacy.ui.messageview

import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.os.IBinder
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.ReaderImageDocument
import app.smallthings.email.legacy.view.ReaderImageResolver
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.SettingsActionRow

internal data class AttachmentListItemModel(
    val attachment: AttachmentViewInfo,
    val isLocked: Boolean,
)

/** Mail owns the attachments and their actions. The dialog admits input only while its window is active. */
internal fun AttachmentListModalBottomSheet(
    anchor: View,
    attachments: ImmutableList<AttachmentListItemModel>,
    sizeFormatter: SizeFormatter,
    onDismissRequest: () -> Unit,
    onAttachmentClick: (AttachmentViewInfo) -> Unit,
    onSaveClick: (AttachmentViewInfo) -> Unit,
    onSaveAllClick: () -> Unit,
): Dialog {
    val context = anchor.context
    val theme = AppCompatR.attr.isLightTheme
    var saveAll: MaterialActionButton? = null
    return showReaderSheet(anchor, onDismissRequest, context.getString(R.string.message_view_attachments_title),
        onDispose = { saveAll?.close() }) { canActivate ->
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var offerSaveAll = false
        attachments.forEachIndexed { index, item ->
            val attachment = item.attachment
            val binding = NativeMessageCapability.sheetRow(
                attachment.isUnavailable, attachment.internalUri != android.net.Uri.EMPTY, item.isLocked, attachment.inlineAttachment,
            )
            if (binding.directory) offerSaveAll = true
            val name = binding.title(context, attachment.displayName)
            val size = attachment.size.takeUnless { it == AttachmentViewInfo.UNKNOWN_SIZE }?.let(sizeFormatter::formatSize)
            val detail = when {
                !binding.canAct -> context.getString(R.string.reader_attachment_unavailable)
                binding.unlock -> context.getString(R.string.locked_attach_unencrypted)
                else -> size
            }
            val row = SettingsActionRow(context, theme).apply {
                val icon = if (item.isLocked) R.drawable.ic_lock else R.drawable.ic_description
                bind(name, detail, context.getDrawable(icon), if (binding.canAct) {
                    { if (canActivate()) onAttachmentClick(attachment) }
                } else null)
                setEdges(index == 0, index == attachments.lastIndex)
            }
            if (binding.canAct) {
                val actions = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                fun action(icon: Int, label: Int, activate: () -> Unit) {
                    val button = RaisedIconAction(context, requireNotNull(context.getDrawable(icon)), context.getString(label), theme)
                    button.bindAction(true) { if (canActivate()) activate() }
                    actions.addView(button, LinearLayout.LayoutParams(-2, -2))
                }
                if (binding.unlock) action(R.drawable.ic_attachment_visibility, R.string.locked_attach_unlock) { onAttachmentClick(attachment) }
                action(R.drawable.ic_download, R.string.save_attachment_action) { onSaveClick(attachment) }
                row.setAccessory(actions, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
            } else if (size != null) {
                val value = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, theme).apply { setLabel(size) }
                row.setAccessory(value, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
            }
            rows.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        val label = context.getString(R.string.message_view_attachments_save_all)
        val footer = if (offerSaveAll) {
            val button = MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT, {
                if (canActivate()) onSaveAllClick()
            }).apply {
                setLeadingIcon(context.getDrawable(R.drawable.ic_download))
            }
            saveAll = button
            LinearLayout(context).apply { gravity = Gravity.END; addView(button, LinearLayout.LayoutParams(-2, -2)) }
        } else null
        SheetContentSlots(rows, footer) {
            saveAll?.bind(label, true, NativeSurfaceMaterial.isDark(context, theme))
        }
    }
}

interface AttachmentDisplayController {
    fun showAttachmentLoadingDialog(attachment: AttachmentViewInfo, onCancel: () -> Unit): DownloadProgress
    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo)

    interface DownloadProgress : AutoCloseable {
        fun update(bytes: Int)
    }
}

interface AttachmentLoadingController {
    fun isStoredPartMissing(part: Part?): Boolean = false


    fun loadAttachment(
        part: Part?,
        listener: MessagingListener
    )
}

class DefaultAttachmentLoadingController(
    private val messagingController: MessagingController,
) : AttachmentLoadingController {
    override fun isStoredPartMissing(part: Part?): Boolean =
        part is LocalPart && messagingController.isStoredAttachmentMissing(part)

    override fun loadAttachment(part: Part?, listener: MessagingListener) {
        val localPart = part as LocalPart
        val accountId = localPart.accountId
        val message = localPart.message
        messagingController.loadAttachment(accountId, message, part, listener)
    }
}

/**
 * Extract recipient names from a message to display them in the message view.
 *
 * This class extracts up to [maxNumberOfDisplayRecipients] recipients from the message and converts them to their
 * display name using an [MessageViewRecipientFormatter].
 */
internal class DisplayRecipientsExtractor(
    private val recipientFormatter: MessageViewRecipientFormatter,
    private val maxNumberOfDisplayRecipients: Int,
) {
    fun extractDisplayRecipients(message: Message, account: LegacyAccount): DisplayRecipients =
        format(selectDisplayRecipients(message, account), account, lookupContacts = true)

    fun selectDisplayRecipients(message: Message, account: LegacyAccount): DisplayRecipientAddresses {
        val toRecipients = message.getRecipients(Message.RecipientType.TO)
        val ccRecipients = message.getRecipients(Message.RecipientType.CC)
        val bccRecipients = message.getRecipients(Message.RecipientType.BCC)

        val numberOfRecipients = toRecipients.size + ccRecipients.size + bccRecipients.size

        val identityAddress = sequenceOf(toRecipients, ccRecipients, bccRecipients)
            .flatMap { addressArray -> addressArray.asSequence() }
            .filter { address -> account.isAnIdentity(address) }
            .firstOrNull()

        val maxAdditionalRecipients = if (identityAddress != null) {
            maxNumberOfDisplayRecipients - 1
        } else {
            maxNumberOfDisplayRecipients
        }

        val addresses = sequenceOf(toRecipients, ccRecipients, bccRecipients)
            .flatMap { addressArray -> addressArray.asSequence() }
            .filter { address -> address !== identityAddress }
            .take(maxAdditionalRecipients)
            .toList()

        val displayedAddresses = if (identityAddress != null) listOf(identityAddress) + addresses else addresses
        return DisplayRecipientAddresses(displayedAddresses, numberOfRecipients)
    }

    fun format(
        recipients: DisplayRecipientAddresses,
        account: LegacyAccount,
        lookupContacts: Boolean,
    ): DisplayRecipients {
        val names = recipients.addresses.map { address ->
            recipientFormatter.getDisplayName(address, account, lookupContacts)
        }
        return DisplayRecipients(names, recipients.numberOfRecipients)
    }
}

internal data class DisplayRecipientAddresses(
    val addresses: List<Address>,
    val numberOfRecipients: Int,
)

internal data class DisplayRecipients(
    val recipientNames: List<CharSequence>,
    val numberOfRecipients: Int,
)

internal data class ReaderHeaderNames(val sender: CharSequence, val recipients: DisplayRecipients)

internal class InboxReaderTheme(
    val reference: MessageReference,
    private val account: LegacyAccount,
    private val databaseId: Long,
    private val stamp: ReaderBodyStamp,
    private val generation: Long,
    private val window: IBinder,
    private val projection: NativeReaderProjection,
) {
    fun coversPress(item: MessageListItem, token: IBinder?): Boolean =
        token === window && item.account === account && item.databaseId == databaseId &&
            generation == ReaderHtmlCache.shared.currentGeneration()

    fun matchesSelected(body: app.smallthings.email.legacy.activity.SelectedReaderBody, theme: SelectedReaderTheme): Boolean =
        body.matchesAuthored(account, stamp, projection.source) && theme.matches(window, projection)

    fun take(info: MessageViewInfo, current: LegacyAccount, token: IBinder?,
        mark: ((String) -> Unit)? = null): NativeReaderProjection? {
        val message = info.message as? LocalMessage ?: return null
        if (token !== window) { mark?.invoke("selected-inbox-window-miss"); return null }
        if (stamp != message.readerBodyStamp) { mark?.invoke("selected-inbox-stamp-miss"); return null }
        if (info.text !== projection.source) { mark?.invoke("selected-inbox-source-miss"); return null }
        return projection.takeIf {
            current === account && current.isFinishedSetup && !current.isOpenPgpProviderConfigured() &&
                reference == message.makeMessageReference() &&
                ReaderHtmlCache.shared.currentGeneration() == generation &&
                !info.isMessageIncomplete && info.cryptoResultAnnotation == null && info.attachments.isNullOrEmpty() &&
                message.isSet(Flag.X_DOWNLOADED_FULL) && !message.isSet(Flag.DELETED) && !message.isSet(Flag.DRAFT)
        }
    }
}

/** One already admitted, drawn Inbox. Never re-enroll rows when the user scrolls or a result is replaced. */
internal class InboxThemePreparation {
    private var list: RecyclerView? = null
    private var job: Job? = null
    private val ready = mutableMapOf<MessageReference, InboxReaderTheme>()
    private val movement = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(view: RecyclerView, state: Int) {
            if (state != RecyclerView.SCROLL_STATE_IDLE) cancelExcept(null)
        }

        override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) cancelExcept(null)
        }
    }
    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val row = view.findChildViewUnder(event.x, event.y)?.let { child -> row(view, child) }
                cancelExcept(row?.messageReference)
            }
            return false
        }
    }
    private val attached = object : View.OnAttachStateChangeListener {
        override fun onViewDetachedFromWindow(view: View) { clear() }
        override fun onViewAttachedToWindow(view: View) = Unit
    }

    private fun row(list: RecyclerView, child: View): MessageListItem? {
        val adapter = list.adapter as? MessageListAdapter ?: return null
        val holder = list.getChildViewHolder(child)
        if (holder.bindingAdapter !== adapter || holder.bindingAdapterPosition == RecyclerView.NO_POSITION) return null
        return adapter.getItemById(holder.itemId)
    }

    fun start(activity: FragmentActivity, visible: RecyclerView, loader: () -> MessageLoaderHelperFactory) {
        clear()
        val window = visible.windowToken ?: return
        if (!visible.isShown || !visible.hasWindowFocus() || visible.scrollState != RecyclerView.SCROLL_STATE_IDLE) return
        val bounds = Rect()
        val rows = (0 until visible.childCount).asSequence().map { visible.getChildAt(it) }
            .filter { it.isShown && it.getLocalVisibleRect(bounds) }.sortedBy { it.top }
            .mapNotNull { row(visible, it) }
            .filter { !it.isInOutbox && !it.hasAttachments && !it.isMessageEncrypted && it.threadCount <= 1 &&
                it.folderId != it.account.draftsFolderId && !it.account.isOpenPgpProviderConfigured() }
            .distinctBy { it.messageReference }.take(2).toList()
        if (rows.isEmpty()) return
        list = visible
        visible.addOnScrollListener(movement)
        visible.addOnItemTouchListener(touch)
        visible.addOnAttachStateChangeListener(attached)
        val colors = activity.nativeReaderPalette()
        val dark = activity.nativeThemeIsDark()
        val quote = "--${activity.packageName.replace('.', '-')}__blockquote-default-border-color"
        val choices = ViewModelProvider(activity)[ReaderColorChoices::class.java]
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val factory = loader()
        job = activity.lifecycleScope.launch {
            val lease = coroutineContext.job
            for (item in rows) {
                val ref = item.messageReference
                val original = choices.usesOriginal(ref)
                val candidate = withContext(Dispatchers.IO) {
                    try {
                        val result = factory.idleInboxHtml(ref, item.databaseId, item.account, generation) { lease.isActive }
                            ?: return@withContext null
                        if (!lease.isActive) return@withContext null
                        val projection = NativeReaderProjection(result.source, colors, dark, quote, original)
                        if (projection.layoutSource().length > 48 * 1024) return@withContext null
                        InboxReaderTheme(ref, item.account, item.databaseId, result.stamp, generation, window, projection)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    } catch (_: LinkageError) {
                        null
                    }
                }
                if (list !== visible || visible.windowToken !== window || !lease.isActive ||
                    generation != ReaderHtmlCache.shared.currentGeneration()) return@launch
                val stillDisplayed = (0 until visible.childCount).any {
                    val child = visible.getChildAt(it)
                    val bound = row(visible, child)
                    child.isShown && child.getLocalVisibleRect(bounds) && bound?.messageReference == ref &&
                        bound.databaseId == item.databaseId && bound.account === item.account
                }
                if (candidate != null && stillDisplayed) {
                    ready[ref] = candidate
                    ReaderOpenQaTrace.markContext("inbox-theme-ready")
                }
            }
        }
    }

    private fun cancelExcept(selected: MessageReference?) {
        job?.cancel()
        job = null
        if (selected == null) ready.clear() else ready.keys.retainAll(setOf(selected))
    }

    // A current authored row already has both products of the optional press: sanitized HTML and its theme.
    fun coversPress(reference: MessageReference, item: MessageListItem, visible: RecyclerView?): Boolean =
        visible != null && visible === list && ready[reference]?.coversPress(item, visible.windowToken) == true

    fun take(reference: MessageReference): InboxReaderTheme? = ready[reference].also { clear() }

    fun clear() {
        cancelExcept(null)
        list?.removeOnScrollListener(movement)
        list?.removeOnItemTouchListener(touch)
        list?.removeOnAttachStateChangeListener(attached)
        list = null
    }
}

/**
 * Remembers the folder last chosen when moving or copying messages, so the folder chooser in the message view can
 * scroll to it next time.
 *
 * Kept in memory only, so it resets when the app restarts.
 */
internal class LastSelectedFolderStore {
    private val folderIds = ConcurrentHashMap<AccountId, Long>()

    fun get(accountId: AccountId): Long? = folderIds[accountId]

    fun set(accountId: AccountId, folderId: Long) {
        folderIds[accountId] = folderId
    }
}

interface MessageHeaderClickListener {
    fun onParticipantsContainerClick()
    fun onViewAllAttachmentsClick()
}

class MessagePrinter(
    private val context: Context,
    private val appName: String,
    private val noSubjectText: String,
) {
    fun print(messageViewInfo: MessageViewInfo, allowRemoteImages: Boolean) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return

        val subject = messageViewInfo.message.subject ?: noSubjectText
        val headerHtml = buildHeaderHtml(messageViewInfo.message)
        val cleanBodyHtml = (messageViewInfo.text ?: "")
            .replace(Regex("(?i)<a\\b[^>]*>"), "")
            .replace(Regex("(?i)</a>"), "")
        val fullHtml = buildFullHtml(headerHtml, cleanBodyHtml, allowRemoteImages)

        val remote = if (allowRemoteImages) {
            ReaderImageResolver(context) { ReaderImageDocument.cacheKey(messageViewInfo) }.also { it.activate() }
        } else null
        val name = "$appName: $subject"
        val adapter = NativeMessagePrintAdapter(context, name, fullHtml, messageViewInfo.attachmentResolver, remote)
        printManager.print(name, adapter, PrintAttributes.Builder().build())
    }

    internal fun buildFullHtml(headerHtml: String, bodyHtml: String, allowRemoteImages: Boolean): String {
        // Enforce local-only image display even when a remote resource is in the WebView cache.
        val imagePolicy = if (allowRemoteImages) "" else
            "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">"
        return """
            <html>
            <head>
                $imagePolicy
                <style>
                    @page {
                        margin: 24px;
                    }
                    .page-wrapper {
                        padding: 24px;
                        font-family: Arial, sans-serif;
                        color: #000;
                    }
                    .page-wrapper > div p {
                        margin: 4px 0;
                    }
                </style>
            </head>
            <body>
                <div class="page-wrapper">
                    $headerHtml
                    $bodyHtml
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    internal fun buildHeaderHtml(message: Message): String {

        val subject = TextUtils.htmlEncode(message.subject ?: noSubjectText)

        val from = message.from
            ?.joinToString(", ") { it.toDisplayString() }
            ?: ""

        val to = message.getRecipients(Message.RecipientType.TO)
            ?.joinToString(", ") { it.toDisplayString() }
            ?: ""

        val date = message.sentDate?.let { sentDate ->
            val dateFormat = DateFormat.getDateFormat(context)
            val timeFormat = DateFormat.getTimeFormat(context)

            "${dateFormat.format(sentDate)}, ${timeFormat.format(sentDate)}"
        } ?: ""

        return """
            <div style="font-size:15px; margin-bottom:16px;">
                <p><b>Subject:</b> $subject</p>
                <p><b>From:</b> $from</p>
                <p><b>Date:</b> $date</p>
                <p><b>To:</b> $to</p>
            </div>
            <hr style="border:none; border-top:1px solid #ccc; margin:12px 0;">
        """.trimIndent()
    }

    private fun Address.toDisplayString(): String {
        val name = personal ?: ""
        return if (name.isNotBlank() && address.isNotBlank()) {
            TextUtils.htmlEncode("$name <$address>")
        } else {
            TextUtils.htmlEncode(address.orEmpty())
        }
    }
}

/** Explicit color choices for messages opened in this reader activity. */
internal class ReaderColorChoices(private val savedState: SavedStateHandle) : ViewModel() {
    fun usesOriginal(reference: MessageReference): Boolean =
        savedState.get<ArrayList<String>>(ORIGINAL)?.contains(reference.toIdentityString()) == true

    fun setOriginal(reference: MessageReference, enabled: Boolean) {
        val key = reference.toIdentityString()
        val choices = ArrayList(savedState.get<ArrayList<String>>(ORIGINAL).orEmpty())
        choices.remove(key)
        if (enabled) choices.add(key)
        savedState[ORIGINAL] = choices
    }

    private companion object {
        const val ORIGINAL = "originalMessageColors"
    }
}

internal object ReaderHeaderLayout {
    data class NameSlot(val width: Int, val gap: Int)
    data class Positions(val nameLeft: Int, val countLeft: Int)

    fun nameSlot(width: Int, countWidth: Int, spacing: Int): NameSlot {
        val remaining = (width - countWidth).coerceAtLeast(0)
        // Reserve the badge and one pixel of name before spending space on a gap.
        val gap = if (countWidth > 0) minOf(spacing, (remaining - 1).coerceAtLeast(0)) else 0
        return NameSlot(remaining - gap, gap)
    }

    fun positions(width: Int, nameWidth: Int, countWidth: Int, gap: Int, rtl: Boolean): Positions {
        val countStart = if (nameWidth > 0) nameWidth + gap else 0
        return if (rtl) Positions(width - nameWidth, width - countStart - countWidth) else Positions(0, countStart)
    }

    fun inlineDate(width: Int, dateWidth: Int, cryptoWidth: Int, textSize: Float, density: Float): Boolean {
        if (dateWidth < 0) return false
        fun dp(value: Int) = (value * density).roundToLong()
        val crypto = if (cryptoWidth < 0) 0L else cryptoWidth + dp(4)
        // A fixed eight-em reserve keeps the date stable as contacts resolve.
        val reserve = maxOf(dp(160), dp(40) + crypto + ceil(textSize * 8).toLong())
        return width.toLong() >= dateWidth + reserve
    }
}
