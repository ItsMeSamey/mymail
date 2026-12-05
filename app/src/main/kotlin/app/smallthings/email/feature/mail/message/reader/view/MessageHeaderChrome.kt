package app.smallthings.email.legacy.view

import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.legacy.FontSizes
import org.smallthingz.ui.NativeTextInk

/**
 * Reverb chrome around retained message-header views. IDs, Android widget types, recipients,
 * account/crypto status, subject expansion and callback ownership stay with MessageHeader.
 */
class MessageHeaderChrome(private val header: MessageHeader, private val fonts: FontSizes) {
    private var paneControlsBound = false

    fun bind(senderInToolbar: Boolean) {
        header.findViewById<NativeReaderAccountBadge>(R.id.account_name)?.let { bindAccountBadge(it) }
        text(header, R.id.subject, MailParagraphRole.SUBJECT, fonts.messageViewSubject)
        text(header, R.id.from, MailParagraphRole.BODY_LARGE, fonts.messageViewSender)
        text(header, R.id.reader_sender_address, MailParagraphRole.BODY_SMALL)
        text(header, R.id.date, MailParagraphRole.BODY_SMALL, fonts.messageViewDate)
        text(header, R.id.recipient_names, MailParagraphRole.BODY_MEDIUM, fonts.messageViewRecipients)
        text(header, R.id.recipient_count, MailParagraphRole.BODY_MEDIUM, fonts.messageViewRecipients)
        NativeXmlTextView.bindNativeTextRoles(header, headerTextRoles)
        val accent = header.context.nativeSemanticPalette().primary
        val subject = header.findViewById<View>(R.id.subject)
        ViewCompat.setAccessibilityHeading(subject, true)
        bindControl(subject, accent)
        paneControlsBound = false
        if (!senderInToolbar) bindPaneControls(accent)
        header.findViewById<ViewGroup>(R.id.attachment_summary_container)?.let { bindAttachmentSummary(it) }
        // Account chip and crypto icon retain their existing semantic colors.
    }

    fun showPaneControls() {
        if (paneControlsBound) return
        bindPaneControls(header.context.nativeSemanticPalette().primary)
    }

    private fun bindPaneControls(accent: Int) {
        header.findViewById<View>(R.id.participants_container).foreground = header.context.readerActionBackground(accent, radiusDp = 0)
        paneControlsBound = true
    }

    fun bindAccountBadge(badge: NativeReaderAccountBadge) {
        text(badge, R.id.account_name, MailParagraphRole.LABEL_LARGE, fonts.messageViewAccountName)
    }

    fun bindAttachmentSummary(summary: ViewGroup) {
        text(summary, R.id.attachment_summary_text, MailParagraphRole.BODY_MEDIUM)
        text(summary, R.id.view_all_attachments, MailParagraphRole.LABEL_LARGE)
        NativeXmlTextView.bindNativeTextRoles(summary, summaryTextRoles)
        val colors = summary.context.nativeSemanticPalette()
        bindControl(summary.findViewById(R.id.view_all_attachments), colors.primary)
        val paperclip = summary.findViewById<TextView>(R.id.attachment_summary_text).compoundDrawablesRelative[0]
        paperclip?.mutate()?.colorFilter = PorterDuffColorFilter(colors.onSurfaceVariant, PorterDuff.Mode.SRC_IN)
    }

    private fun bindControl(view: View, accent: Int) {
        val start = view.paddingStart
        val top = view.paddingTop
        val end = view.paddingEnd
        val bottom = view.paddingBottom
        view.background = view.context.readerActionBackground(accent)
        view.setPaddingRelative(start, top, end, bottom)
    }

    private fun text(owner: View, id: Int, role: MailParagraphRole, customSize: Int = FontSizes.FONT_DEFAULT) {
        owner.findViewById<TextView>(id).bindHeaderTypography(role, customSize)
    }

    private companion object {
        val headerTextRoles = mapOf(
            R.id.subject to NativeTextInk.CONTENT,
            R.id.from to NativeTextInk.CONTENT,
            R.id.reader_sender_address to NativeTextInk.MUTED,
            R.id.date to NativeTextInk.MUTED,
            R.id.recipient_names to NativeTextInk.MUTED,
            R.id.recipient_count to NativeTextInk.MUTED,
        )
        val summaryTextRoles = mapOf(
            R.id.attachment_summary_text to NativeTextInk.MUTED,
            R.id.view_all_attachments to NativeTextInk.ACCENT,
        )
    }
}
