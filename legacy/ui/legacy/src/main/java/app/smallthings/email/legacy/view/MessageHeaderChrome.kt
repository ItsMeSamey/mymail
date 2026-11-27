package app.smallthings.email.legacy.view

import android.graphics.Typeface
import android.content.res.ColorStateList
import android.view.View
import android.os.Build
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/**
 * Reverb chrome around retained message-header views. IDs, Android widget types, recipients,
 * account/crypto status, subject expansion and callback ownership stay with MessageHeader.
 */
class MessageHeaderChrome(private val header: MessageHeader, private val fonts: FontSizes) {
    private val group = header.context.reverbUiEnvironment().appearance.groupSurfaces.settingsGroup
        .create(header.context)

    init {
        val rows = List(header.childCount) { header.getChildAt(it) }
        header.removeAllViews()
        rows.forEach { row ->
            group.addRow(row, NativeGroupLayout.LayoutParams(row.layoutParams as LinearLayout.LayoutParams))
        }
        header.addView(group, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    fun bind() {
        val ui = header.context.reverbUiEnvironment()
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        // Retained Android labels have no native animated-ink binding. Publish their palette and
        // the recipe surface atomically, avoiding a light/dark crossfade with unreadable text.
        recipe.bindImmediately(group, ui.colors)
        val inset = (16f * header.resources.displayMetrics.density).roundToInt()
        (group.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = inset
            marginEnd = inset
            topMargin = inset / 2
            bottomMargin = inset / 2
            group.layoutParams = this
        }
        header.findViewById<NativeReaderAccountBadge>(R.id.account_name)?.let { bindAccountBadge(it, ui) }
        ui.text(header, R.id.subject, NativeTypographyRole.TITLE_LARGE, fonts.messageViewSubject)
        ui.text(header, R.id.from, NativeTypographyRole.BODY_LARGE, fonts.messageViewSender)
        ui.text(header, R.id.date, NativeTypographyRole.BODY_SMALL, fonts.messageViewDate)
        ui.text(header, R.id.recipient_names, NativeTypographyRole.BODY_MEDIUM, fonts.messageViewRecipients)
        ui.text(header, R.id.recipient_count, NativeTypographyRole.BODY_MEDIUM, fonts.messageViewRecipients)
        NativeXmlTextView.bindNativeTextRoles(header, ui, headerTextRoles)
        listOf(R.id.menu_primary_action, R.id.menu_overflow).forEach { id ->
            header.findViewById<ImageView>(id).setColorFilter(ui.colors.ink)
        }
        val controls = ControlStyle(header.context, ui.colors.pageControls)
        listOf(R.id.flagged, R.id.menu_primary_action, R.id.menu_overflow).forEach { id ->
            bindControl(header.findViewById(id), controls)
        }
        header.findViewById<View>(R.id.participants_container).foreground = controls.background(radius = 0)
        header.findViewById<ViewGroup>(R.id.attachment_summary_container)?.let { bindAttachmentSummary(it, ui) }
        // Account chip, star selection and crypto icon retain their existing semantic colors.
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
        for (index in 0 until summary.childCount) {
            (summary.getChildAt(index) as? ImageView)?.imageTintList = ColorStateList.valueOf(ui.colors.muted)
        }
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
