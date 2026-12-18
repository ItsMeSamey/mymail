package app.smallthings.email.feature.notification.api.ui

import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerGlobalVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_check_error_notifications
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_learn_more
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_some_messages_need_attention
import app.smallthings.email.feature.notification.resources.api.notificationString
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.collections.immutable.persistentListOf
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeWindowBackdrop

/** Native equivalents of the released banner spacing, typography, shapes and severity colors. */
internal class NativeNotificationCards(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private val dark = context.nativeThemeIsDark()
    private val scheme = context.nativeSemanticPalette(dark)

    fun dp(value: Int) = (value * density).roundToInt()

    private fun palette(severity: NotificationSeverity): Pair<Int, Int> = when (severity) {
        NotificationSeverity.Fatal, NotificationSeverity.Critical -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.surfaceContainerHigh to scheme.onSurface
    }

    private fun label(text: CharSequence, color: Int, medium: Boolean, lines: Int = Int.MAX_VALUE) =
        MailParagraph(context, if (medium) MailParagraphRole.TITLE_SMALL else MailParagraphRole.BANNER_BODY, color).apply {
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            setPlainText(text.toString())
        }

    private fun MailParagraph.hasHiddenText(): Boolean {
        val measured = layout ?: return false
        if (measured.lineCount > maxLines) return true
        val last = measured.lineCount - 1
        return last >= 0 && (measured.getEllipsisCount(last) > 0 || measured.getLineEnd(last) < text.length)
    }

    private fun button(action: NotificationAction, color: Int, onAction: (NotificationAction) -> Unit): MaterialActionButton {
        val button = MaterialActionButton(context, MaterialActionButton.Role.STATUS_TEXT) { onAction(action) }
        // Resolve labels against the screen Context so its selected locale is respected.
        val title = action.labelResource?.let { context.notificationString(it) } ?: action.label
        button.bindStatus(title, dark, color)
        if (action is NotificationAction.ViewSupportArticle) {
            button.setLeadingIcon(context.getDrawable(R.drawable.email_notification_open_in_new))
        }
        return button
    }

    fun global(visual: BannerGlobalVisual, onAction: (NotificationAction) -> Unit): View {
        val (background, foreground) = palette(visual.severity)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            this.background = NativeWindowBackdrop.foreground(background, dark)
            addView(icon(foreground, when (visual.severity) {
                NotificationSeverity.Fatal, NotificationSeverity.Critical -> R.drawable.ic_report
                NotificationSeverity.Warning -> R.drawable.ic_warning
                else -> R.drawable.email_notification_info
            }), LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(label(visual.message, foreground, true, 1),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8); marginEnd = dp(8)
                })
            visual.action?.let { addView(button(it, foreground, onAction)) }
        }
    }

    fun inline(visual: BannerInlineVisual, clipped: Boolean, onAction: (NotificationAction) -> Unit): View {
        val (background, foreground) = palette(visual.severity)
        val displayedTitle = if (clipped) visual.title.take(BannerInlineVisual.MAX_TITLE_LENGTH) else visual.title
        val displayedSupportingText = if (clipped) {
            visual.supportingText.take(BannerInlineVisual.MAX_SUPPORTING_TEXT_LENGTH)
        } else {
            visual.supportingText
        }
        val maxLines = if (clipped) 2 else Int.MAX_VALUE
        val title = label(displayedTitle, foreground, true, maxLines)
        val supportingText = label(displayedSupportingText, foreground, false, maxLines)
        val hitTextLimit = displayedTitle.length < visual.title.length ||
            displayedSupportingText.length < visual.supportingText.length
        val learnMore = if (clipped) {
            button(
                NotificationAction.CustomAction(context.notificationString(Res.string.banner_inline_notification_learn_more)),
                foreground,
            ) { onAction(NotificationAction.OpenNotificationCentre) }.apply { visibility = View.GONE }
        } else {
            null
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            val heading = object : LinearLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    // The heading is measured before the action group, so Learn more participates
                    // in the same pass as the ellipsized text that makes it necessary.
                    if (learnMore != null) {
                        val needsDetails = hitTextLimit || title.hasHiddenText() ||
                            supportingText.hasHiddenText()
                        learnMore.visibility = if (needsDetails) View.VISIBLE else View.GONE
                    }
                }
            }.apply {
                orientation = LinearLayout.HORIZONTAL
                addView(icon(foreground, when (visual.severity) {
                    NotificationSeverity.Fatal, NotificationSeverity.Critical -> R.drawable.ic_report
                    NotificationSeverity.Warning -> R.drawable.ic_warning
                    else -> R.drawable.email_notification_info
                }), LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(supportingText,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
            }
            addView(heading)
            addView(InlineActionLayout(context, dp(8)).apply {
                if (learnMore != null) addAction(learnMore)
                visual.actions.forEach { action -> addAction(button(action, foreground, onAction)) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) })
        }
        val radius = 12f * density
        val border = GradientDrawable().apply {
            cornerRadius = radius
            setStroke(ceil(density).toInt(), foreground)
            setColor(android.graphics.Color.TRANSPARENT)
        }
        return FrameLayout(context).apply {
            this.background = NativeWindowBackdrop.foreground(background, dark)
            this.foreground = border
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    fun summary(onAction: (NotificationAction) -> Unit): View = inline(
        BannerInlineVisual(
            title = context.notificationString(Res.string.banner_inline_notification_check_error_notifications),
            supportingText = context.notificationString(Res.string.banner_inline_notification_some_messages_need_attention),
            severity = NotificationSeverity.Critical,
            actions = persistentListOf(NotificationAction.OpenNotificationCentre),
        ),
        clipped = false,
        onAction = onAction,
    )

    private fun icon(tint: Int, resource: Int) = ImageView(context).apply {
        setImageResource(resource); setColorFilter(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun releaseTree(view: View) {
        if (view is AutoCloseable) { view.close(); return }
        if (view is ViewGroup) for (i in 0 until view.childCount) releaseTree(view.getChildAt(i))
    }

    fun releaseChildren(parent: ViewGroup) {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            releaseTree(child)
        }
        parent.removeAllViews()
    }
}

private class InlineActionLayout(context: Context, private val gap: Int) :
    LinearLayout(context) {

    init {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }

    fun addAction(target: MaterialActionButton) {
        addView(target, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val visibleActions = (0 until childCount).map { getChildAt(it) as MaterialActionButton }
            .filter { it.visibility != View.GONE }
        val preferredWidth = visibleActions.sumOf { it.preferredWidth() } + gap * (visibleActions.size - 1).coerceAtLeast(0)
        val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            preferredWidth > MeasureSpec.getSize(widthMeasureSpec)

        orientation = if (stack) VERTICAL else HORIZONTAL
        visibleActions.forEachIndexed { index, target ->
            (target.layoutParams as LayoutParams).apply {
                marginStart = if (!stack && index > 0) gap else 0
                topMargin = if (stack && index > 0) gap else 0
                resolveLayoutDirection(this@InlineActionLayout.layoutDirection)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
