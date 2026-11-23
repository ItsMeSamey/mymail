package app.smallthings.email.feature.notification.api.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.TouchDelegate
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.R
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerGlobalVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_check_error_notifications
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_some_messages_need_attention
import app.smallthings.email.feature.notification.resources.api.notificationString
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_learn_more
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.Paragraph
import smallthingz.ui.text.ParagraphIntrinsics
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.Constraints
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Native equivalents of the released banner spacing, typography, shapes and severity colors. */
internal class NativeNotificationCards(private val context: Context) {
    private val density = Density(context)
    private val resolver = createFontFamilyResolver(context)
    // Resolve the selected application theme from this wrapped Context, not the system night mode.
    private val scheme = context.nativeColorScheme()
    private val groupRecipes = NativeUiAppearance.Default.groupSurfaces
    fun dp(value: Int) = (value * density.density).roundToInt()
    private fun palette(severity: NotificationSeverity): Pair<Int, Int> = when (severity) {
        NotificationSeverity.Fatal, NotificationSeverity.Critical ->
            groupRecipes.feedback.fillColor(scheme, NativeFeedbackTone.ERROR) to
                groupRecipes.feedback.inkColor(scheme, NativeFeedbackTone.ERROR)
        // The library's warning group is neutral; severity remains in the warning icon and text.
        NotificationSeverity.Warning -> groupRecipes.settingsWarning.fillColor(scheme) to scheme.settingsControls.content
        else -> groupRecipes.feedback.fillColor(scheme, NativeFeedbackTone.INFO) to
            groupRecipes.feedback.inkColor(scheme, NativeFeedbackTone.INFO)
    }

    fun label(text: CharSequence, color: Int, medium: Boolean, lines: Int = Int.MAX_VALUE) =
        ParagraphView(context, TextStyle(fontSize = 14.sp, lineHeight = 20.sp,
            fontWeight = if (medium) FontWeight.Medium else FontWeight.Normal,
            letterSpacing = if (medium) 0.1.sp else 0.25.sp), density, resolver, color).apply {
            setText(text.toString())
            setTextLayout(maxLines = lines, overflow = TextOverflow.Ellipsis)
        }

    fun button(action: NotificationAction, color: Int, onAction: (NotificationAction) -> Unit): View {
        val button = NativeMaterialButtonView(context, filled = false,
            textStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
            density = density, resolver = resolver,
            style = NativeMaterialButtonStyle(horizontalPaddingDp = 12, minimumHeightDp = 40,
                iconSizeDp = 16, iconGapDp = 8),
            onClick = { onAction(action) })
        // Resolve labels against the screen Context so its selected locale is respected.
        val title = action.labelResource?.let { context.notificationString(it) } ?: action.label
        button.bind(title, true, Color.TRANSPARENT, color)
        if (action is NotificationAction.ViewSupportArticle) {
            button.setLeadingIcon(context.getDrawable(R.drawable.email_notification_open_in_new))
        }
        // Match the source TextButton: 40dp visual surface inside a 48dp interactive slot.
        return object : FrameLayout(context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                // Match the source interactive-size modifier at fractional display densities.
                val childLeft = ((width - button.measuredWidth) / 2f).roundToInt()
                val childTop = ((height - button.measuredHeight) / 2f).roundToInt()
                button.layout(childLeft, childTop,
                    childLeft + button.measuredWidth, childTop + button.measuredHeight)
                touchDelegate = TouchDelegate(Rect(0, 0, width, height), button)
            }
        }.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(button, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ))
        }
    }

    fun global(visual: BannerGlobalVisual, onAction: (NotificationAction) -> Unit): View {
        val (background, foreground) = palette(visual.severity)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            setBackgroundColor(background)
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
        val (background, foreground) = palette(NotificationSeverity.Critical)
        val displayedTitle = if (clipped) visual.title.take(100) else visual.title
        val displayedSupportingText = if (clipped) visual.supportingText.take(200) else visual.supportingText
        val supportingText = label(displayedSupportingText, foreground, false, if (clipped) 2 else Int.MAX_VALUE)
        val learnMore = button(
            NotificationAction.CustomAction(context.notificationString(Res.string.banner_inline_notification_learn_more)),
            foreground,
        ) { onAction(NotificationAction.OpenNotificationCentre) }.apply { visibility = View.GONE }
        if (clipped) supportingText.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.width > 0) {
                val paragraph = Paragraph(
                    paragraphIntrinsics = ParagraphIntrinsics(
                        text = displayedSupportingText.toString(),
                        style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.Normal, letterSpacing = 0.25.sp),
                        density = density,
                        fontFamilyResolver = resolver,
                    ),
                    constraints = Constraints(maxWidth = view.width),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val nextVisibility = if (paragraph.didExceedMaxLines) View.VISIBLE else View.GONE
                if (learnMore.visibility != nextVisibility) learnMore.visibility = nextVisibility
            }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            this.background = GradientDrawable().apply {
                setColor(background)
                cornerRadius = 12f * density.density
                setStroke(ceil(density.density).toInt(), foreground)
            }
            val heading = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(icon(foreground, R.drawable.ic_report), LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(displayedTitle, foreground, true, if (clipped) 2 else Int.MAX_VALUE))
                    addView(supportingText,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
            }
            addView(heading)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                if (clipped) addView(learnMore)
                visual.actions.forEach { action -> addView(button(action, foreground, onAction),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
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
