package app.smallthings.email.legacy.view

import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import android.view.View
import android.os.Build
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.android.R
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/**
 * Reverb chrome around retained message-header views. IDs, Android widget types, recipients,
 * account/crypto status, subject expansion and callback ownership stay with MessageHeader.
 */
class MessageHeaderChrome(private val header: MessageHeader, private val fonts: FontSizes) {
    private var paneControlsBound = false

    fun bind(senderInToolbar: Boolean) {
        val ui = header.context.reverbUiEnvironment()
        header.findViewById<NativeReaderAccountBadge>(R.id.account_name)?.let { bindAccountBadge(it, ui) }
        ui.text(header, R.id.subject, NativeTypographyRole.TITLE_LARGE, fonts.messageViewSubject)
        ui.text(header, R.id.from, NativeTypographyRole.BODY_LARGE, fonts.messageViewSender)
        ui.text(header, R.id.reader_sender_address, NativeTypographyRole.BODY_SMALL)
        ui.text(header, R.id.date, NativeTypographyRole.BODY_SMALL, fonts.messageViewDate)
        ui.text(header, R.id.recipient_names, NativeTypographyRole.BODY_MEDIUM, fonts.messageViewRecipients)
        ui.text(header, R.id.recipient_count, NativeTypographyRole.BODY_MEDIUM, fonts.messageViewRecipients)
        NativeXmlTextView.bindNativeTextRoles(header, ui, headerTextRoles)
        val controls = ControlStyle(header.context, ui.colors.pageControls)
        val subject = header.findViewById<View>(R.id.subject)
        ViewCompat.setAccessibilityHeading(subject, true)
        bindControl(subject, controls)
        val star = header.findViewById<ImageView>(R.id.flagged)
        val starControls = ControlStyle(header.context, ui.colors.pageControls.copy(selection = Color.TRANSPARENT))
        star.imageTintList = starControls.foregroundStates(normal = ui.colors.ink, selected = ui.colors.primary)
        bindControl(star, starControls)
        paneControlsBound = false
        if (!senderInToolbar) bindPaneControls(ui, controls)
        header.findViewById<ViewGroup>(R.id.attachment_summary_container)?.let { bindAttachmentSummary(it, ui) }
        // Account chip and crypto icon retain their existing semantic colors.
    }

    fun showPaneControls() {
        if (paneControlsBound) return
        val ui = header.context.reverbUiEnvironment()
        bindPaneControls(ui, ControlStyle(header.context, ui.colors.pageControls))
    }

    private fun bindPaneControls(ui: ReverbUiEnvironment, controls: ControlStyle) {
        for (id in intArrayOf(R.id.menu_primary_action, R.id.menu_overflow)) {
            val action = header.findViewById<ImageView>(id)
            action.setColorFilter(ui.colors.ink)
            bindControl(action, controls)
        }
        header.findViewById<View>(R.id.participants_container).foreground = controls.background(radius = 0)
        paneControlsBound = true
    }

    @JvmOverloads
    fun bindAccountBadge(badge: NativeReaderAccountBadge, ui: ReverbUiEnvironment = badge.context.reverbUiEnvironment()) {
        ui.text(badge, R.id.account_name, NativeTypographyRole.LABEL_LARGE, fonts.messageViewAccountName)
    }

    @JvmOverloads
    fun bindAttachmentSummary(summary: ViewGroup, ui: ReverbUiEnvironment = header.context.reverbUiEnvironment()) {
        ui.text(summary, R.id.attachment_summary_text, NativeTypographyRole.BODY_MEDIUM)
        ui.text(summary, R.id.view_all_attachments, NativeTypographyRole.LABEL_LARGE)
        NativeXmlTextView.bindNativeTextRoles(summary, ui, summaryTextRoles)
        bindControl(summary.findViewById(R.id.view_all_attachments), ControlStyle(summary.context, ui.colors.pageControls))
        val paperclip = summary.findViewById<TextView>(R.id.attachment_summary_text).compoundDrawablesRelative[0]
        paperclip?.mutate()?.colorFilter = PorterDuffColorFilter(ui.colors.muted, PorterDuff.Mode.SRC_IN)
    }

    private fun bindControl(view: View, controls: ControlStyle) {
        val start = view.paddingStart
        val top = view.paddingTop
        val end = view.paddingEnd
        val bottom = view.paddingBottom
        view.background = controls.background()
        view.setPaddingRelative(start, top, end, bottom)
    }

    private fun ReverbUiEnvironment.text(owner: View, id: Int, role: NativeTypographyRole, customSize: Int = FontSizes.FONT_DEFAULT) {
        val view = owner.findViewById<TextView>(id)
        val style = appearance.typography[role]
        val size = if (customSize == FontSizes.FONT_DEFAULT) style.fontSize.value else customSize.toFloat()
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        val weight = style.fontWeight?.weight ?: 400
        view.typeface = if (Build.VERSION.SDK_INT >= 28) {
            Typeface.create(view.typeface, weight, false)
        } else {
            Typeface.create(view.typeface, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
        view.letterSpacing = if (style.letterSpacing.isSp) style.letterSpacing.value / size else 0f
        val lineHeightSp = style.lineHeight.value * size / style.fontSize.value
        TextViewCompat.setLineHeight(view, TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, lineHeightSp, header.resources.displayMetrics,
        ).roundToInt())
    }

    private companion object {
        val headerTextRoles = mapOf(
            R.id.subject to NativeTextRole.CONTENT,
            R.id.from to NativeTextRole.CONTENT,
            R.id.reader_sender_address to NativeTextRole.MUTED,
            R.id.date to NativeTextRole.MUTED,
            R.id.recipient_names to NativeTextRole.MUTED,
            R.id.recipient_count to NativeTextRole.MUTED,
        )
        val summaryTextRoles = mapOf(
            R.id.attachment_summary_text to NativeTextRole.MUTED,
            R.id.view_all_attachments to NativeTextRole.ACCENT,
        )
    }
}
