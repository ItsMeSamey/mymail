package app.smallthings.email.legacy.ui.messageview

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.WorkerThread
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.TooltipCompat
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.legacy.helper.ContactNameProvider
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.helper.MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import java.security.MessageDigest
import kotlin.math.roundToInt
import org.smallthingz.ui.ToolbarIconAction

/**
 * Get the display name for a recipient to be shown in the message view screen.
 */
internal interface MessageViewRecipientFormatter {
    fun getDisplayName(address: Address, account: LegacyAccount, lookupContact: Boolean = true): CharSequence
}

internal class RealMessageViewRecipientFormatter(
    private val contactNameProvider: ContactNameProvider,
    private val showCorrespondentNames: Boolean,
    private val showContactNames: Boolean,
    private val meText: String,
) : MessageViewRecipientFormatter {
    override fun getDisplayName(address: Address, account: LegacyAccount, lookupContact: Boolean): CharSequence {
        val identity = account.findIdentity(address)
        if (identity != null) {
            return getIdentityName(identity, account)
        }

        return if (!showCorrespondentNames) {
            address.address
        } else if (lookupContact && showContactNames) {
            contactNameProvider.getNameForAddress(address.address) ?: buildDisplayName(address)
        } else {
            buildDisplayName(address)
        }
    }

    private fun getIdentityName(identity: Identity, account: LegacyAccount): String {
        return if (account.identities.size == 1) {
            meText
        } else {
            identity.description ?: identity.name ?: identity.email ?: meText
        }
    }

    private fun buildDisplayName(address: Address): CharSequence {
        return address.personal?.takeIf {
            it.isNotBlank() && !it.equals(meText, ignoreCase = true) && !isSpoofAddress(it)
        } ?: address.address
    }

    private fun isSpoofAddress(displayName: String): Boolean {
        val atIndex = displayName.indexOf('@')
        return if (atIndex > 0) {
            displayName[atIndex - 1] != '('
        } else {
            false
        }
    }
}

internal fun createMessageViewRecipientFormatter(
    contactNameProvider: ContactNameProvider,
    resources: Resources,
    messageListPreferencesManager: MessageListPreferencesManager,
): MessageViewRecipientFormatter {
    val messageListSettings = messageListPreferencesManager.getConfig()
    return RealMessageViewRecipientFormatter(
        contactNameProvider = contactNameProvider,
        showCorrespondentNames = messageListSettings.isShowCorrespondentNames,
        showContactNames = messageListSettings.isShowContactName,
        meText = resources.getString(R.string.message_view_to_me_text),
    )
}

@ConsistentCopyVisibility
internal data class ReaderDocumentRequest private constructor(
    private val sourceMessage: String,
    private val kind: Kind,
    private val attachmentUri: Uri? = null,
    private val selectedAttachment: AttachmentViewInfo? = null,
    private val destination: Uri? = null,
    private val bulkSelection: String? = null,
) {
    private enum class Kind(val slot: Int) {
        EXPORT_MESSAGE(0), SAVE_ATTACHMENT(1), SAVE_ATTACHMENTS_TO_DIRECTORY(2),
    }

    fun withDestination(uri: Uri) = copy(destination = uri)

    fun resolve(
        messageReference: MessageReference,
        messageInfo: MessageViewInfo?,
        loadFailed: Boolean,
    ): Resolution {
        val target = destination ?: return Resolution.Waiting
        if (sourceMessage != messageReference.toIdentityString()) return Resolution.Unavailable
        // The plan may request a check, never turn one type of picker grant into another.
        when (NativeMessageCapability.picker(kind.slot, loadFailed, bulkSelection != null, messageInfo != null)) {
            1 -> return Resolution.Waiting
            2 -> return if (kind == Kind.EXPORT_MESSAGE) Resolution.ExportMessage(target) else Resolution.Unavailable
            3 -> if (kind != Kind.SAVE_ATTACHMENT || loadFailed) return Resolution.Unavailable
            4 -> {
                if (kind != Kind.SAVE_ATTACHMENTS_TO_DIRECTORY || loadFailed || messageInfo == null ||
                    bulkSelection == null) return Resolution.Unavailable
                val attachments = messageInfo.attachments.orEmpty().filter { it.canSaveToReaderDirectory }
                return if (selectionDigest(attachments) == bulkSelection) Resolution.SaveAttachments(attachments, target)
                    else Resolution.Unavailable
            }
            else -> return Resolution.Unavailable
        }

        messageInfo ?: return Resolution.Unavailable
        val ordinary = messageInfo.attachments.orEmpty()
        val extra = messageInfo.extraAttachments.orEmpty()
        val facts = ByteArray(Math.addExact(ordinary.size, extra.size))
        var offset = 0
        fun collect(parts: List<AttachmentViewInfo>) {
            for (candidate in parts) facts[offset++] = when {
                candidate.internalUri != attachmentUri -> 0
                candidate === selectedAttachment -> 2
                else -> 1
            }.toByte()
        }
        collect(ordinary)
        collect(extra)
        val index = NativeMessageCapability.selectedPart(facts)
        if (index !in facts.indices) return Resolution.Unavailable
        val attachment = if (index < ordinary.size) ordinary[index] else extra[index - ordinary.size]
        return if (attachment.hasReaderActions) {
            Resolution.SaveAttachment(attachment, target)
        } else {
            Resolution.Unavailable
        }
    }

    fun toBundle(): Bundle = Bundle().apply {
        putString("message", sourceMessage)
        putString("kind", kind.name)
        putString("attachmentUri", attachmentUri?.toString())
        putString("destination", destination?.toString())
        if (bulkSelection != null) putString("bulkSelectionV1", bulkSelection)
    }

    sealed interface Resolution {
        data object Waiting : Resolution
        data object Unavailable : Resolution
        data class SaveAttachments(val attachments: List<AttachmentViewInfo>, val directory: Uri) : Resolution
        data class ExportMessage(val destination: Uri) : Resolution
        data class SaveAttachment(val attachment: AttachmentViewInfo, val destination: Uri) : Resolution
    }

    companion object {
        fun exportMessage(messageReference: MessageReference) =
            ReaderDocumentRequest(messageReference.toIdentityString(), Kind.EXPORT_MESSAGE)

        fun saveAttachmentsToDirectory(
            messageReference: MessageReference,
            attachments: List<AttachmentViewInfo>,
        ): ReaderDocumentRequest? {
            val selection = selectionDigest(attachments) ?: return null
            return ReaderDocumentRequest(messageReference.toIdentityString(), Kind.SAVE_ATTACHMENTS_TO_DIRECTORY,
                bulkSelection = selection)
        }

        // A fixed-size saved state even when the message contains many parts. The provider URI identifies
        // the part, and its name and MIME type determine the file offered to the destination provider.
        private fun selectionDigest(attachments: List<AttachmentViewInfo>): String? {
            if (attachments.isEmpty()) return null
            val fields = arrayOfNulls<String>(Math.multiplyExact(attachments.size, 3))
            for ((i, part) in attachments.withIndex()) {
                if (!part.canSaveToReaderDirectory || part.internalUri.scheme != ContentResolver.SCHEME_CONTENT) return null
                fields[3 * i] = part.internalUri.toString()
                fields[3 * i + 1] = part.displayName
                fields[3 * i + 2] = part.mimeType
            }
            val bytes = NativeMessageCapability.directorySelection(fields) ?: return null
            return MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        }

        fun saveAttachment(messageReference: MessageReference, attachment: AttachmentViewInfo) =
            ReaderDocumentRequest(
                messageReference.toIdentityString(), Kind.SAVE_ATTACHMENT, attachment.internalUri, attachment,
            )

        fun fromBundle(state: Bundle): ReaderDocumentRequest? {
            val message = state.getString("message") ?: return null
            val kind = Kind.entries.firstOrNull { it.name == state.getString("kind") } ?: return null
            val attachmentUri = state.getString("attachmentUri").contentUri()
            if (kind == Kind.SAVE_ATTACHMENT && attachmentUri == null) return null
            val destination = state.getString("destination").contentUri()
            return ReaderDocumentRequest(message, kind, attachmentUri, destination = destination,
                bulkSelection = state.getString("bulkSelectionV1"))
        }

        private fun String?.contentUri(): Uri? = this?.let(Uri::parse)
            ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }
}

/** Keeps the subject actions together in reading order, wrapping whole controls in narrow panes. */
class ReaderHeaderActions(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        bindMessages(false, emptyList()) { }
        bindImages(false, false) { }
    }

    internal fun bindMessages(
        active: Boolean,
        replies: List<ReplyAction>,
        activate: (View) -> Unit,
    ) {
        val focusedId = findFocus()?.id
        for (id in messageActionIds) findViewById<View>(id)?.let(::retire)
        val ink = context.nativeSemanticPalette().primary
        val reply = addAction(R.id.reader_header_reply, R.drawable.ic_reply, R.string.reply_action,
            active && replies.isNotEmpty(), ink, activate)
        val forward = addAction(R.id.reader_header_forward, R.drawable.ic_forward, R.string.forward_action,
            active, ink, activate)
        findViewById<View>(R.id.show_pictures)?.let(::bringChildToFront)
        when (focusedId) {
            reply.id -> if (reply.isEnabled) reply.requestFocus()
            forward.id -> if (forward.isEnabled) forward.requestFocus()
        }
    }

    internal fun bindImages(
        show: Boolean,
        enabled: Boolean,
        showing: Boolean = false,
        sameBody: Boolean = false,
        activate: (View) -> Unit,
    ) {
        val old = findViewById<View>(R.id.show_pictures)
        val wasFocused = old?.hasFocus() == true
        val restoreAccessibilityFocus = sameBody && old?.isAccessibilityFocused == true
        if (old != null) retire(old)
        val button = addAction(R.id.show_pictures, if (showing) R.drawable.ic_reader_hide_images else R.drawable.ic_image,
            if (showing) R.string.message_view_hide_remote_images_action else R.string.message_view_show_remote_images_action,
            show && enabled, context.nativeSemanticPalette().primary, activate)
        button.visibility = if (show) VISIBLE else GONE
        if (show && enabled && wasFocused) button.requestFocus()
        if (show && enabled && restoreAccessibilityFocus) {
            button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun addAction(id: Int, icon: Int, label: Int, enabled: Boolean, ink: Int, activate: (View) -> Unit): ToolbarIconAction {
        val description = context.getString(label)
        val button = ToolbarIconAction(context, null, description, AppCompatR.attr.isLightTheme).apply {
            this.id = id
            bindGlyph(context.getDrawable(icon), 24f)
            bindInk(ink)
            bindAction(enabled) { activate(this) }
            importantForAccessibility = if (enabled) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            TooltipCompat.setTooltipText(this, description)
        }
        val size = (48 * resources.displayMetrics.density).roundToInt()
        addView(button, LayoutParams(size, size))
        return button
    }

    private fun retire(button: View) {
        (button as ToolbarIconAction).cancelInput()
        button.bindAction(false) {}
        button.setOnClickListener(null)
        removeView(button)
    }

    override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(attrs: AttributeSet) = LayoutParams(context, attrs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val badge = findViewById<android.widget.TextView>(R.id.account_name)
        if (badge != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val limit = (MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd).coerceAtLeast(2) / 2
            if (badge.maxWidth != limit) badge.maxWidth = limit
        }
        measureChildren(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val naturalWidth = (0 until childCount).sumOf { index ->
            getChildAt(index).let { if (it.visibility == GONE) 0 else it.measuredWidth }
        } + paddingLeft + paddingRight
        val width = resolveSize(naturalWidth, widthMeasureSpec)
        val height = arrange(width, layout = false)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        arrange(right - left, layout = true)
    }

    private fun arrange(width: Int, layout: Boolean): Int {
        val available = width - paddingStart - paddingEnd
        val target = (48 * resources.displayMetrics.density).roundToInt()
        var used = 0
        var top = paddingTop
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            val childWidth = child.measuredWidth
            if (used > 0 && used + childWidth > available) {
                top += rowHeight
                used = 0
                rowHeight = 0
            }
            if (layout) {
                val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - paddingStart - used - childWidth
                    else paddingStart + used
                val childTop = if (child.id == R.id.account_name)
                    top + (target - child.measuredHeight).coerceAtLeast(0) / 2
                    else top
                child.layout(left, childTop, left + childWidth, childTop + child.measuredHeight)
            }
            used += childWidth
            rowHeight = maxOf(rowHeight, child.measuredHeight, target)
        }
        return top + rowHeight + paddingBottom
    }
    private companion object {
        val messageActionIds = intArrayOf(R.id.reader_header_reply, R.id.reader_header_forward)
    }

}

/**
 * Tries to find an [Intent.ACTION_VIEW] Intent that can be used to view an attachment.
 */
internal class ViewIntentFinder(private val context: Context) {
    @WorkerThread
    fun getBestViewIntent(contentUri: Uri, displayName: String?, mimeType: String): Intent {
        val inferred = MimeTypeUtil.getMimeTypeByExtension(displayName)
        var order = NativeMessageCapability.viewerOrder(MimeTypeUtil.isDefaultMimeType(mimeType), inferred == mimeType)
        // Two bits per probe; even the last (unconditional launch) intent is queried.
        while (true) {
            val candidate = when (order and 3) {
                1 -> mimeType
                2 -> inferred
                3 -> DEFAULT_ATTACHMENT_MIME_TYPE
                else -> error("Invalid attachment viewer order")
            }
            val intent = createViewIntentForAttachmentProviderUri(contentUri, candidate)
            order = order ushr 2
            val matches = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            if (matches.size != 0 || order == 0) return intent
        }
    }

    private fun createViewIntentForAttachmentProviderUri(contentUri: Uri, mimeType: String): Intent {
        val uri = AttachmentTempFileProvider.getMimeTypeUri(contentUri, mimeType)

        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addUiIntentFlags()
        }
    }

    private fun Intent.addUiIntentFlags() {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    }
}
