package app.smallthings.email.feature.notification.api.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag
import app.smallthings.email.feature.notification.api.ui.host.InAppNotificationHostStateHolder
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerGlobalVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.SnackbarVisual
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_check_error_notifications
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_learn_more
import app.smallthings.email.feature.notification.resources.api.banner_inline_notification_some_messages_need_attention
import app.smallthings.email.feature.notification.resources.api.notificationString
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeWindowBackdrop

/**
 * Restores caller-owned banner expansion, collapse and fade without retaining action authority.
 * The old host used a 300 ms size transform holding its initial height for the first quarter.
 * Platform ValueAnimator owns system duration scaling; durations are never multiplied here.
 */
internal class NativeBannerMotion(
    private val host: LinearLayout,
    private val canAnimate: () -> Boolean,
    private val clear: () -> Unit,
) {
    var isRetiring = false
        private set
    private var animator: ValueAnimator? = null
    private var pending = false
    private var startHeight = 0
    private var targetHeight = 0
    private var lastNaturalHeight = -1
    private var progress = 1f
    private var heightStartProgress = 0.25f
    private var startAlpha = 1f
    private var targetAlpha = 1f
    private var originalAccessibility = host.importantForAccessibility
    private var hidingAccessibility = false

    fun replace(hasContent: Boolean, replaceContent: () -> Unit) {
        // Cancel a retained DOWN before revoking the old content. Native button actions also have
        // the host's generation guard, including accessibility/keyboard activation.
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { host.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        val shownHeight = if (host.visibility != View.VISIBLE) 0 else
            if (pending || animator != null) currentHeight() else host.height
        stopAnimator()
        pending = false
        restoreAccessibility()
        isRetiring = !hasContent
        val animate = host.isAttachedToWindow && canAnimate() && ValueAnimator.areAnimatorsEnabled()
        if (!hasContent && (!animate || host.childCount == 0 || shownHeight == 0)) {
            finish()
            return
        }
        if (hasContent) replaceContent()
        host.visibility = View.VISIBLE
        if (!animate) {
            finish()
            return
        }
        startHeight = shownHeight
        progress = 0f
        heightStartProgress = 0.25f
        startAlpha = if (hasContent) 0f else host.alpha
        targetAlpha = if (hasContent) 1f else 0f
        host.alpha = startAlpha
        if (isRetiring) {
            originalAccessibility = host.importantForAccessibility
            hidingAccessibility = true
            host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        pending = true
        host.requestLayout()
    }

    /** Called after normal child measurement, so wrapping, fonts and width remain authoritative. */
    fun measuredHeight(naturalHeight: Int): Int {
        val nextHeight = if (isRetiring) 0 else naturalHeight
        if (!pending && animator == null && lastNaturalHeight >= 0 &&
            nextHeight != lastNaturalHeight && !isRetiring && host.isAttachedToWindow &&
            canAnimate() && ValueAnimator.areAnimatorsEnabled()) {
            startHeight = host.height
            progress = 0f
            heightStartProgress = 0.25f
            startAlpha = 1f
            targetAlpha = 1f
            pending = true
        }
        if (animator != null && nextHeight != targetHeight) {
            // Rebase the height channel before replacing its target. A wrapping/learn-more
            // update must not multiply its new distance by already elapsed progress.
            startHeight = currentHeight()
            heightStartProgress = progress
        }
        lastNaturalHeight = nextHeight
        targetHeight = nextHeight
        if (pending) {
            pending = false
            if (!host.isAttachedToWindow || !canAnimate() || !ValueAnimator.areAnimatorsEnabled()) {
                finish()
                return nextHeight
            }
            start()
        }
        return if (animator != null) currentHeight() else nextHeight
    }

    private fun currentHeight(): Int {
        val heightProgress = if (heightStartProgress >= 1f) 1f else
            ((progress - heightStartProgress) / (1f - heightStartProgress)).coerceIn(0f, 1f)
        return (startHeight + (targetHeight - startHeight) * heightProgress).roundToInt().coerceAtLeast(0)
    }

    private fun start() {
        val next = ValueAnimator.ofFloat(0f, 1f)
        animator = next
        next.duration = 300L
        next.interpolator = LinearInterpolator()
        next.addUpdateListener {
            if (animator === next) {
                progress = it.animatedValue as Float
                host.alpha = startAlpha + (targetAlpha - startAlpha) * progress
                host.requestLayout()
            }
        }
        next.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === next) finish()
            }
        })
        next.start()
    }

    private fun stopAnimator() {
        val previous = animator
        animator = null
        previous?.removeAllListeners()
        previous?.removeAllUpdateListeners()
        previous?.cancel()
    }

    private fun restoreAccessibility() {
        if (hidingAccessibility) {
            hidingAccessibility = false
            host.importantForAccessibility = originalAccessibility
        }
    }

    fun finish() {
        stopAnimator()
        pending = false
        progress = 1f
        host.alpha = 1f
        restoreAccessibility()
        if (isRetiring) {
            if (host.childCount > 0) clear()
            host.visibility = View.GONE
            lastNaturalHeight = 0
        }
        host.requestLayout()
    }
}

/** Retained native notification surface. Collection follows both attachment and screen lifecycle. */
class NativeInAppNotificationHost(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onActionClick: (NotificationAction) -> Unit,
    enabled: ImmutableSet<DisplayInAppNotificationFlag> = DisplayInAppNotificationFlag.AllNotifications,
    private val onSnackbarNotificationEvent: suspend (SnackbarVisual) -> Unit = {},
    private val eventFilter: (InAppNotification) -> Boolean = { true },
    private val stream: InAppNotificationStream = GlobalContext.get().get(),
) : LinearLayout(context) {
    private val holder = InAppNotificationHostStateHolder(enabled)
    private var collection: Job? = null
    private var notifications: Set<InAppNotification> = emptySet()
    private val cards = NativeNotificationCards(context)
    private var renderedBanners: Pair<BannerGlobalVisual?, Set<BannerInlineVisual>>? = null
    private var renderGeneration = 0L
    private val motion = NativeBannerMotion(this,
        canAnimate = { lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        clear = { cards.releaseChildren(this) })
    private val motionLifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY) motion.finish()
    }

    init {
        orientation = VERTICAL
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycleOwner.lifecycle.addObserver(motionLifecycle)
        collection?.cancel()
        collection = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    stream.notifications.collect { current ->
                        val next = current.filter(eventFilter).toSet()
                        (notifications - next).forEach(holder::dismiss)
                        (next - notifications).forEach(holder::showInAppNotification)
                        notifications = next
                    }
                }
                launch {
                    holder.currentInAppNotificationHostState.collect { state ->
                        val banners = state.bannerGlobalVisual to state.bannerInlineVisuals
                        // Snackbar bookkeeping must not rebuild cards or restart their entry motion.
                        if (renderedBanners != banners) {
                            renderedBanners = banners
                            val generation = ++renderGeneration
                            val action: (NotificationAction) -> Unit = { selected ->
                                if (generation == renderGeneration && !motion.isRetiring &&
                                    isAttachedToWindow &&
                                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                    onActionClick(selected)
                                }
                            }
                            val hasContent = banners.first != null || banners.second.isNotEmpty()
                            motion.replace(hasContent) {
                                cards.releaseChildren(this@NativeInAppNotificationHost)
                                banners.first?.let { visual ->
                                    addView(cards.global(visual, action),
                                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                                }
                                val inline = banners.second
                                val visible = if (inline.size > 2) inline.take(1) else inline.toList()
                                visible.forEach { visual ->
                                    addView(cards.inline(visual, clipped = true, onAction = action), cardLayout())
                                }
                                if (inline.size > 2) addView(cards.summary(action), cardLayout())
                            }
                        }
                    }
                }
                launch {
                    holder.currentInAppNotificationHostState.collect { state ->
                        state.snackbarVisual?.let { visual ->
                            try { onSnackbarNotificationEvent(visual) } finally { holder.dismiss(visual) }
                        }
                    }
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, resolveSize(motion.measuredHeight(measuredHeight), heightMeasureSpec))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (motion.isRetiring) true else super.dispatchTouchEvent(event)

    override fun onDetachedFromWindow() {
        lifecycleOwner.lifecycle.removeObserver(motionLifecycle)
        motion.finish()
        collection?.cancel()
        collection = null
        super.onDetachedFromWindow()
    }

    private fun cardLayout() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        setMargins(cards.dp(16), cards.dp(4), cards.dp(16), 0)
    }
}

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
