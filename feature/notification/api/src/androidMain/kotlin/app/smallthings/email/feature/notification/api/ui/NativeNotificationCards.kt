package app.smallthings.email.feature.notification.api.ui

import smallthingz.ui.components.NativeSurfaceStyle
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeForeground
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.R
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
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp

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

    fun button(action: NotificationAction, color: Int, onAction: (NotificationAction) -> Unit): NativeButtonTouchTarget {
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
        // Keep the same intrinsic button and callback inside the library's 48dp target.
        return NativeButtonTouchTarget(button)
    }

    fun global(visual: BannerGlobalVisual, onAction: (NotificationAction) -> Unit): View {
        val (background, foreground) = palette(visual.severity)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(8), 0, dp(8), 0)
            this.background = NativeForeground.foregroundBackground(scheme.pageControls, background)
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
                        val needsDetails = hitTextLimit || title.currentParagraph?.didExceedMaxLines == true ||
                            supportingText.currentParagraph?.didExceedMaxLines == true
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
            addView(InlineActionLayout(context, dp(8), density.density).apply {
                if (learnMore != null) addAction(learnMore)
                visual.actions.forEach { action -> addAction(button(action, foreground, onAction)) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) })
        }
        val style = NativeSurfaceStyle(
            fillColor = background, cornerRadiusDp = 12f, outlineColor = foreground,
            outlineWidthDp = ceil(density.density) / density.density,
        )
        return NativeSurface(context, style).apply {
            NativeForeground.bindSurface(this, scheme.pageControls, style)
            addView(content, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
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

private class InlineActionLayout(context: Context, private val gap: Int, private val density: Float) :
    LinearLayout(context) {

    init {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }

    fun addAction(target: NativeButtonTouchTarget) {
        addView(target, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val visibleActions = (0 until childCount).map { getChildAt(it) as NativeButtonTouchTarget }
            .filter { it.visibility != View.GONE }
        val preferredWidth = visibleActions.sumOf { target ->
            maxOf(target.button.preferredWidth(compact = false), (target.button.minimumTouchTargetDp * density).roundToInt())
        } + gap * (visibleActions.size - 1).coerceAtLeast(0)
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
