package app.smallthings.email.feature.notification.api.ui.dialog

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.R
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.resources.api.notificationString
import kotlinx.collections.immutable.ImmutableSet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** One expanded notification route; the library owns its real modal window and input runtime. */
class NativeErrorNotificationsSheet(
    anchor: View,
    private val onDismiss: () -> Unit,
    private val onNotificationActionClick: (NotificationAction) -> Unit,
) : AutoCloseable {
    private val initial = anchor.context.reverbUiEnvironment()
    private var closed = false
    private val closeGlyph = object : NativeActionDescriptionView(
        anchor.context, anchor.context.getString(android.R.string.cancel),
    ) {
        private val glyph = context.getDrawable(R.drawable.email_notification_close)!!.mutate()
        override fun onDraw(canvas: android.graphics.Canvas) {
            glyph.setBounds(0, 0, width, height)
            glyph.draw(canvas)
        }
        fun tint(color: Int) { glyph.setTint(color); invalidate() }
    }
    private val sheet = reverbActionSheet(
        anchor,
        initial.appearance.modals.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        anchor.context.getString(R.string.email_notification_errors_title),
        onDismiss = ::requestOwnerDismissal,
        closeIcon = NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeGlyph.bindAccessibility(cursor) { node(closeGlyph) } },
            closeGlyph::tint,
        ),
    )
    /** Android window handle; native implementation types stay inside this module. */
    val dialog: android.app.Dialog get() = sheet

    private val body = InteropBody(sheet.context) { bindAppearance() }
    private val content = LinearLayout(sheet.context).apply { orientation = LinearLayout.VERTICAL }
    private val actions = FrameLayout(sheet.context)
    private val input = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val cards = linkedMapOf<BannerInlineVisual, ErrorCard>()

    init {
        body.addView(content, FrameLayout.LayoutParams(-1, -2))
        sheet.setContent(
            body, actions,
            listOf(sheet.contentContext.hit(body, listOf(input), minimumTouchTarget = Size.Zero)),
            scrollable = true,
        )
        bindAppearance()
    }

    fun show() = sheet.show()

    fun submit(visuals: ImmutableSet<BannerInlineVisual>) {
        if (closed) return
        val removed = cards.keys.filter { it !in visuals }
        removed.forEach { visual ->
            cards.remove(visual)?.let { content.removeView(it.group); it.close() }
        }
        val ui = sheet.context.reverbUiEnvironment()
        visuals.forEachIndexed { index, visual ->
            val card = cards.getOrPut(visual) { ErrorCard(sheet.context, visual, ui) { action ->
                if (!closed) onNotificationActionClick(action)
            } }
            if (card.group.parent == null) {
                content.addView(card.group, index, LinearLayout.LayoutParams(-1, -2))
            } else if (content.indexOfChild(card.group) != index) {
                content.removeView(card.group)
                content.addView(card.group, index)
            }
            (card.group.layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = if (index == 0) 0 else
                    (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).roundToInt()
            }
            card.bind(ui)
        }
        content.requestLayout()
    }

    /** Palette rebinding keeps the sheet, card identities and native scroll owner intact. */
    fun bindAppearance() {
        if (closed) return
        val ui = sheet.context.reverbUiEnvironment()
        sheet.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        sheet.bind(sheet.context.getString(R.string.email_notification_errors_title), ::requestOwnerDismissal)
        cards.values.forEach { it.bind(ui) }
    }

    // A canceled Back animation may finish during modal runtime teardown.
    private fun requestOwnerDismissal() {
        if (!closed && sheet.isShowing) onDismiss()
    }

    override fun close() {
        if (closed) return
        closed = true
        sheet.dismiss()
        input.close()
        cards.values.forEach(ErrorCard::close)
        cards.clear()
        content.removeAllViews()
    }

    private class InteropBody(context: Context, private val configurationChanged: () -> Unit) :
        FrameLayout(context), NativeAndroidInteropHost {
        override val nativeInteropRequests = NativeAndroidInteropRequests()
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            nativeInteropRequests.request(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            configurationChanged()
        }
    }

    private class ErrorCard(
        context: Context,
        private val visual: BannerInlineVisual,
        initial: ReverbUiEnvironment,
        onAction: (NotificationAction) -> Unit,
    ) : AutoCloseable {
        val group = initial.appearance.detailCards.createGroup(context)
        private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val heading = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        private val icon = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(when (visual.severity) {
                NotificationSeverity.Fatal, NotificationSeverity.Critical -> R.drawable.ic_report
                NotificationSeverity.Warning -> R.drawable.ic_warning
                else -> R.drawable.email_notification_info
            })
        }
        private val title = ParagraphView(context,
            initial.appearance.typography[NativeTypographyRole.TITLE_SMALL],
            initial.textDensity, initial.fontResolver, initial.colors.onSurface).apply {
            setText(visual.title.toString())
        }
        private val detail = ParagraphView(context,
            initial.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            initial.textDensity, initial.fontResolver, initial.colors.onSurfaceVariant).apply {
            setText(visual.supportingText.toString())
        }
        private val buttons = visual.actions.map { action ->
            NativeMaterialButtonView(context, initial.appearance.buttons.neutralText,
                initial.textDensity, initial.fontResolver, onClick = { onAction(action) }).apply {
                if (action is NotificationAction.ViewSupportArticle) {
                    setLeadingIcon(context.getDrawable(R.drawable.email_notification_open_in_new))
                }
            } to action
        }

        init {
            val recipe = initial.appearance.detailCards
            fun dp(value: Int) = (value * initial.textDensity.density).roundToInt()
            column.setPadding(dp(recipe.paddingDp), dp(recipe.paddingDp), dp(recipe.paddingDp), dp(recipe.paddingDp))
            heading.addView(icon, LinearLayout.LayoutParams(dp(recipe.markerGlyphSizeDp), dp(recipe.markerGlyphSizeDp)))
            heading.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(recipe.compactGapDp) })
            column.addView(heading, LinearLayout.LayoutParams(-1, -2))
            column.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(recipe.bodyGapDp) })
            buttons.forEach { (button, _) ->
                column.addView(NativeButtonTouchTarget(button), LinearLayout.LayoutParams(-1, -2))
            }
            group.addRow(column, NativeGroupLayout.LayoutParams(-1, -2))
            bind(initial)
        }

        fun bind(ui: ReverbUiEnvironment) {
            group.setPalette(ui.colors.pageControls.surface, ui.colors.pageControls.outline)
            val severityInk = when (visual.severity) {
                NotificationSeverity.Fatal, NotificationSeverity.Critical -> ui.colors.error
                NotificationSeverity.Warning -> ui.colors.tertiary
                else -> ui.colors.primary
            }
            icon.setColorFilter(severityInk)
            title.animateTextColor(ui.colors.onSurface)
            detail.animateTextColor(ui.colors.onSurfaceVariant)
            title.setTypography(ui.appearance.typography[NativeTypographyRole.TITLE_SMALL], ui.textDensity, ui.fontResolver)
            detail.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            buttons.forEach { (button, action) ->
                val label = action.labelResource?.let { button.context.notificationString(it) } ?: action.label
                button.bindTypography(ui.appearance.buttons.neutralText.labelStyle, ui.textDensity, ui.fontResolver)
                button.bind(label, true, ui.colors.buttonPalette)
            }
        }

        override fun close() {
            buttons.forEach { it.first.close() }
            (title as? AutoCloseable)?.close()
            (detail as? AutoCloseable)?.close()
        }
    }
}

