package app.smallthings.email.feature.notification.api.ui.dialog

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.resources.api.notificationString
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableSet
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.ToolbarIconAction
import org.smallthingz.ui.settingsGroupBackground

fun interface ErrorNotificationsDialogFragmentFactory {
    fun show(fragmentManager: FragmentManager)
}

fun interface ErrorNotificationsDialogFragmentActionListener {
    fun onNotificationActionClick(action: NotificationAction)
}

/** The sheet owns its retained cards. Mail admits actions through the visible, resumed window. */
class NativeErrorNotificationsSheet(
    private val activity: Activity,
    private val onDismiss: () -> Unit,
    private val onNotificationActionClick: (NotificationAction) -> Unit,
) : AutoCloseable {
    private val context: Context = activity
    private var closed = false
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val cards = linkedMapOf<BannerInlineVisual, ErrorCard>()
    private val title = MailParagraph(context, MailParagraphRole.TITLE_LARGE, context.nativeSemanticPalette().onSurface)
        .apply { isAccessibilityHeading = true }
    private val closeAction = ToolbarIconAction(context, context.getDrawable(R.drawable.email_notification_close),
        context.getString(R.string.outbox_delivery_close), AppCompatR.attr.isLightTheme).apply {
        bindAction(true, ::requestDismissal)
    }
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            val target = (48 * resources.displayMetrics.density).roundToInt()
            addView(closeAction, LinearLayout.LayoutParams(target, target))
        }, LinearLayout.LayoutParams(-1, -2))
        addView(content, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = (12 * resources.displayMetrics.density).roundToInt()
        })
    }
    private val sheet: PortableDialogWindow = PortableDialogWindow(
        context, activity.window, "", "", "", null, AppCompatR.attr.isLightTheme,
        takeover = ((activity.window.decorView.findViewTreeLifecycleOwner() as? ReverbSheetWindowOwner)
            ?: activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots(body, onEnvironmentChanged = ::bindCards),
    ) { if (!closed) onDismiss() }

    val dialog get() = sheet.dialog

    init {
        dialog.setTitle(title.text)
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun requestDismissal() {
        if (!closed && sheet.acceptsContentAction()) sheet.requestDismissal()
    }

    fun show() = dialog.show()
    fun setOwnerResumed(resumed: Boolean) = sheet.setOwnerResumed(resumed)

    fun submit(visuals: ImmutableSet<BannerInlineVisual>) {
        if (closed) return
        cards.keys.filter { it !in visuals }.forEach { visual ->
            cards.remove(visual)?.let { content.removeView(it.group); it.close() }
        }
        val dark = context.nativeThemeIsDark()
        val colors = context.nativeSemanticPalette(dark)
        visuals.forEachIndexed { index, visual ->
            val card = cards.getOrPut(visual) {
                ErrorCard(context, visual, colors) { action ->
                    if (!closed && sheet.acceptsContentAction()) onNotificationActionClick(action)
                }
            }
            if (content.indexOfChild(card.group) != index) {
                content.removeView(card.group)
                content.addView(card.group, index, LinearLayout.LayoutParams(-1, -2))
            }
            (card.group.layoutParams as LinearLayout.LayoutParams).topMargin =
                if (index == 0) 0 else (12 * context.resources.displayMetrics.density).roundToInt()
            card.bind(colors, dark)
        }
        content.requestLayout()
    }

    fun bindAppearance() {
        if (closed) return
        sheet.rebindEnvironment()
        dialog.setTitle(title.text)
    }

    private fun bindCards() {
        if (closed) return
        val dark = context.nativeThemeIsDark()
        val colors = context.nativeSemanticPalette(dark)
        title.setPlainText(context.getString(R.string.email_notification_errors_title))
        title.animateTextColor(colors.onSurface)
        closeAction.contentDescription = context.getString(R.string.outbox_delivery_close)
        closeAction.bindInk(colors.onSurface)
        cards.values.forEach { it.bind(colors, dark) }
    }

    override fun close() {
        if (closed) return
        closed = true
        closeAction.cancelInput()
        closeAction.bindAction(false) {}
        cards.values.forEach(ErrorCard::close)
        cards.clear()
        content.removeAllViews()
        if (dialog.isShowing) dialog.dismiss()
        sheet.close()
    }

    private class ErrorCard(
        private val context: Context,
        private val visual: BannerInlineVisual,
        initial: NativeSemanticPalette,
        onAction: (NotificationAction) -> Unit,
    ) : AutoCloseable {
        val group = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
        }
        private val icon = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(when (visual.severity) {
                NotificationSeverity.Fatal, NotificationSeverity.Critical -> R.drawable.ic_report
                NotificationSeverity.Warning -> R.drawable.ic_warning
                else -> R.drawable.email_notification_info
            })
        }
        private val title = MailParagraph(context, MailParagraphRole.TITLE_SMALL, initial.onSurface)
            .apply { setPlainText(visual.title.toString()) }
        private val detail = MailParagraph(context, MailParagraphRole.BODY_MEDIUM, initial.onSurfaceVariant)
            .apply { setPlainText(visual.supportingText.toString()) }
        private val buttons = visual.actions.map { action ->
            MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT) { onAction(action) }.apply {
                if (action is NotificationAction.ViewSupportArticle) {
                    setLeadingIcon(context.getDrawable(R.drawable.email_notification_open_in_new))
                }
            } to action
        }

        init {
            fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
            group.setPadding(dp(16), dp(16), dp(16), dp(16))
            val heading = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
                addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            }
            group.addView(heading, LinearLayout.LayoutParams(-1, -2))
            group.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            buttons.forEach { (button, _) -> group.addView(button, LinearLayout.LayoutParams(-1, -2)) }
        }

        fun bind(colors: NativeSemanticPalette, dark: Boolean) {
            group.background = settingsGroupBackground(context, AppCompatR.attr.isLightTheme)
            icon.setColorFilter(when (visual.severity) {
                NotificationSeverity.Fatal, NotificationSeverity.Critical -> colors.error
                NotificationSeverity.Warning -> colors.tertiary
                else -> colors.primary
            })
            title.animateTextColor(colors.onSurface)
            detail.animateTextColor(colors.onSurfaceVariant)
            buttons.forEach { (button, action) ->
                button.bind(action.labelResource?.let { context.notificationString(it) } ?: action.label, true, dark)
            }
        }

        override fun close() = buttons.forEach { it.first.close() }
    }
}
