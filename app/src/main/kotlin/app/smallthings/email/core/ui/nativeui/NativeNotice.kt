package app.smallthings.email.core.ui.nativeui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeInputGate
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.interaction.view.isNativeClickActivationKey
import smallthingz.ui.text.NativeTypographyRole

/**
 * One transient native message, independent of the state holder which requested it.
 * [show] is nonblocking. A handle is terminal after dismissal; create a new one for a new message.
 */
class NativeNotice private constructor(
    private val anchor: View,
    private val parent: ViewGroup,
    text: CharSequence,
    private val duration: Int,
) : AutoCloseable {
    private enum class State { NEW, WAITING, SHOWN, DISMISSED }
    private var state = State.NEW
    private val handler = Handler(Looper.getMainLooper())
    private val callbacks = mutableListOf<Callback>()
    private var action: View.OnClickListener? = null
    private var actionDelivered = false
    private var entranceComplete = false
    private var pauseReasons = 0
    private var remainingMillis = 0L
    private var deadline = 0L
    private var lifecycleOwner: LifecycleOwner? = null
    private val timeout = Runnable { finish(Callback.DISMISS_EVENT_TIMEOUT) }
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = finish(Callback.DISMISS_EVENT_MANUAL)
    }
    private val anchorListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (state == State.WAITING) present() }
        override fun onViewDetachedFromWindow(v: View) = finish(Callback.DISMISS_EVENT_MANUAL)
    }
    private val parentLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateInsets() }

    /** A direct Coordinator/FrameLayout child, also used by the native FAB's avoidance behavior. */
    val view = NativeNoticeHost(anchor.context, text,
        admitted = ::acceptsAction,
        performAction = ::performAction,
        pause = ::setPaused,
        swipe = { finish(Callback.DISMISS_EVENT_SWIPE) },
        detached = { finish(Callback.DISMISS_EVENT_MANUAL) },
    )

    fun setAction(label: CharSequence?, listener: View.OnClickListener?): NativeNotice = apply {
        requireMainThread()
        check(state != State.DISMISSED) { "Notice is already dismissed" }
        action = listener?.takeUnless { label.isNullOrEmpty() }
        view.bindAction(if (action == null) null else label)
        if (state == State.SHOWN) restartTimeout()
    }

    fun setAction(@StringRes label: Int, listener: View.OnClickListener): NativeNotice =
        setAction(anchor.context.getText(label), listener)

    fun addCallback(callback: Callback): NativeNotice = apply {
        requireMainThread()
        check(state != State.DISMISSED) { "Notice is already dismissed" }
        callbacks += callback
    }

    fun show() {
        requireMainThread()
        if (state == State.DISMISSED) return
        if (state == State.SHOWN) { restartTimeout(); return }
        if (state == State.WAITING) return
        state = State.WAITING
        anchor.addOnAttachStateChangeListener(anchorListener)
        if (!observeOwner()) return
        if (anchor.isAttachedToWindow && parent.isAttachedToWindow) present()
    }

    fun dismiss() = finish(Callback.DISMISS_EVENT_MANUAL)
    override fun close() = dismiss()

    private fun observeOwner(): Boolean {
        val owner = anchor.findViewTreeLifecycleOwner()
        if (owner !== lifecycleOwner) {
            lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
            lifecycleOwner = owner
            if (owner?.lifecycle?.currentState == Lifecycle.State.DESTROYED) {
                finish(Callback.DISMISS_EVENT_MANUAL)
                return false
            }
            owner?.lifecycle?.addObserver(lifecycleObserver)
        }
        return state != State.DISMISSED
    }

    private fun present() {
        if (state != State.WAITING || !anchor.isAttachedToWindow || !parent.isAttachedToWindow) return
        if (!observeOwner()) return
        departing.remove(parent)?.finishVisualExit()
        current[parent]?.finish(Callback.DISMISS_EVENT_CONSECUTIVE)
        if (state != State.WAITING) return
        // An old dismissal callback may synchronously publish a newer notice. Newest publication wins.
        if (current[parent] != null) { finish(Callback.DISMISS_EVENT_CONSECUTIVE); return }
        current[parent] = this
        state = State.SHOWN
        // The new child may never receive a focus-loss callback for an already unfocused window.
        view.updateWindowFocusPause(parent.hasWindowFocus())
        val margins = when (parent) {
            is CoordinatorLayout -> CoordinatorLayout.LayoutParams(-1, -2).apply {
                gravity = Gravity.BOTTOM
                insetEdge = Gravity.BOTTOM
            }
            else -> FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        }
        view.prepareEntrance {
            entranceComplete = true
            if (state == State.SHOWN) restartTimeout()
        }
        parent.addView(view, margins)
        parent.addOnLayoutChangeListener(parentLayoutListener)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets -> updateInsets(); insets }
        ViewCompat.requestApplyInsets(view)
        updateInsets()
        callbacks.toList().forEach { if (state == State.SHOWN) it.onShown(this) }
    }

    private fun acceptsAction(): Boolean = state == State.SHOWN && !actionDelivered &&
        current[parent] === this && anchor.isAttachedToWindow && view.isAttachedToWindow &&
        view.isShown && view.hasWindowFocus() &&
        (lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)

    private fun performAction() {
        if (!acceptsAction()) return
        val accepted = action ?: return
        actionDelivered = true
        try { accepted.onClick(view) } finally { finish(Callback.DISMISS_EVENT_ACTION) }
    }

    private fun restartTimeout() {
        if (!entranceComplete) return
        handler.removeCallbacks(timeout)
        remainingMillis = recommendedDuration().toLong()
        if (remainingMillis >= 0 && pauseReasons == 0) scheduleTimeout()
    }

    private fun recommendedDuration(): Int {
        if (duration == LENGTH_INDEFINITE) return -1
        val normal = when (duration) { LENGTH_SHORT -> 1500; LENGTH_LONG -> 2750; else -> duration }
        val accessibility = anchor.context.getSystemService(AccessibilityManager::class.java)
        if (Build.VERSION.SDK_INT >= 29) {
            val flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS or
                if (action != null) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0
            return accessibility?.getRecommendedTimeoutMillis(normal, flags) ?: normal
        }
        return if (action != null && accessibility?.isTouchExplorationEnabled == true) -1 else normal
    }

    private fun scheduleTimeout() {
        if (state != State.SHOWN || remainingMillis < 0 || pauseReasons != 0) return
        deadline = SystemClock.uptimeMillis() + remainingMillis
        handler.postDelayed(timeout, remainingMillis)
    }

    private fun setPaused(reason: Int, paused: Boolean) {
        if (state != State.SHOWN) return
        val previous = pauseReasons
        pauseReasons = if (paused) pauseReasons or reason else pauseReasons and reason.inv()
        if (!entranceComplete) return
        if (previous == 0 && pauseReasons != 0 && remainingMillis >= 0) {
            remainingMillis = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            handler.removeCallbacks(timeout)
        } else if (previous != 0 && pauseReasons == 0) scheduleTimeout()
    }

    private fun updateInsets() {
        if (state != State.SHOWN || view.parent !== parent || parent.width == 0) return
        val location = IntArray(2)
        parent.getLocationOnScreen(location)
        val visible = Rect()
        parent.getWindowVisibleDisplayFrame(visible)
        val root = parent.rootView
        val rootLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        if (visible.isEmpty) visible.set(rootLocation[0], rootLocation[1], rootLocation[0] + root.width, rootLocation[1] + root.height)
        val insets = ViewCompat.getRootWindowInsets(view)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val safeLeft = max(visible.left, rootLocation[0] + (insets?.left ?: 0))
        val safeRight = minOf(visible.right, rootLocation[0] + root.width - (insets?.right ?: 0))
        // The visible frame already accounts for adjustResize/adjustPan and the IME.
        val safeBottom = minOf(visible.bottom, rootLocation[1] + root.height - (insets?.bottom ?: 0))
        val gap = view.outerInsetPx
        // Bottom gravity already positions children inside parent padding. Only add the
        // unsafe portion not consumed by that padding (for example a root IME inset).
        val left = gap + (safeLeft - location[0] - parent.paddingLeft).coerceAtLeast(0)
        val right = gap + (location[0] + parent.width - parent.paddingRight - safeRight).coerceAtLeast(0)
        val bottom = gap + (location[1] + parent.height - parent.paddingBottom - safeBottom).coerceAtLeast(0)
        val params = view.layoutParams as ViewGroup.MarginLayoutParams
        if (params.leftMargin != left || params.rightMargin != right || params.bottomMargin != bottom) {
            params.leftMargin = left; params.rightMargin = right; params.bottomMargin = bottom
            view.layoutParams = params
        }
    }

    private fun finish(reason: Int) {
        requireMainThread()
        if (state == State.DISMISSED) return
        val animateExit = state == State.SHOWN && reason != Callback.DISMISS_EVENT_CONSECUTIVE &&
            anchor.isAttachedToWindow && parent.isAttachedToWindow &&
            lifecycleOwner?.lifecycle?.currentState != Lifecycle.State.DESTROYED
        state = State.DISMISSED
        handler.removeCallbacks(timeout)
        action = null
        anchor.removeOnAttachStateChangeListener(anchorListener)
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        parent.removeOnLayoutChangeListener(parentLayoutListener)
        ViewCompat.setOnApplyWindowInsetsListener(view, null)
        if (current[parent] === this) current.remove(parent)
        view.retire()
        if (animateExit) {
            departing.remove(parent)?.finishVisualExit()
            departing[parent] = view
            view.animateExit(reason == Callback.DISMISS_EVENT_SWIPE) {
                if (departing[parent] === view) departing.remove(parent)
                (view.parent as? ViewGroup)?.removeView(view)
            }
        } else {
            view.finishVisualExit()
            (view.parent as? ViewGroup)?.removeView(view)
        }
        val finishedCallbacks = callbacks.toList()
        callbacks.clear()
        finishedCallbacks.forEach { it.onDismissed(this, reason) }
    }

    abstract class Callback {
        open fun onShown(notice: NativeNotice) = Unit
        open fun onDismissed(notice: NativeNotice, event: Int) = Unit

        companion object {
            const val DISMISS_EVENT_SWIPE = 0
            const val DISMISS_EVENT_ACTION = 1
            const val DISMISS_EVENT_TIMEOUT = 2
            const val DISMISS_EVENT_MANUAL = 3
            const val DISMISS_EVENT_CONSECUTIVE = 4
        }
    }

    companion object {
        const val LENGTH_INDEFINITE = -2
        const val LENGTH_SHORT = -1
        const val LENGTH_LONG = 0
        private val current = WeakHashMap<ViewGroup, NativeNotice>()
        private val departing = WeakHashMap<ViewGroup, NativeNoticeHost>()

        @JvmStatic fun make(anchor: View, text: CharSequence, duration: Int): NativeNotice {
            requireMainThread()
            require(duration >= LENGTH_INDEFINITE)
            var candidate: View? = anchor
            var fallback: FrameLayout? = null
            while (candidate != null) {
                if (candidate is CoordinatorLayout) return NativeNotice(anchor, candidate, text, duration)
                if (candidate is FrameLayout) {
                    if (candidate.id == android.R.id.content) return NativeNotice(anchor, candidate, text, duration)
                    fallback = candidate
                }
                candidate = candidate.parent as? View
            }
            return NativeNotice(anchor, requireNotNull(fallback) { "Notice needs a window content host" }, text, duration)
        }

        @JvmStatic fun make(anchor: View, @StringRes text: Int, duration: Int): NativeNotice =
            make(anchor, anchor.context.getText(text), duration)

        private fun requireMainThread() = check(Looper.myLooper() == Looper.getMainLooper()) {
            "Native notices are owned by the main thread"
        }
    }
}

/** Public marker for native FAB/coordinator avoidance; all presentation is owned native-library content. */
class NativeNoticeHost internal constructor(
    context: Context,
    text: CharSequence,
    private var admitted: (() -> Boolean)?,
    private var performAction: (() -> Unit)?,
    private var pause: ((Int, Boolean) -> Unit)?,
    private var swipe: (() -> Unit)?,
    private var detached: (() -> Unit)?,
) : FrameLayout(context), NativeInputGate {
    private var environment = context.reverbUiEnvironment()
    private val feedback = environment.appearance.groupSurfaces.feedback
    private val surface = NativeSurface(context, surfaceStyle())
    private val label = NativeText(context, environment.colors.pageControls, textStyle()).apply {
        this.text = text
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val action = object : NativeMaterialButtonView(
        context, environment.appearance.buttons.text, environment.textDensity, environment.fontResolver,
        onClick = { if (acceptsNativeInput) performAction?.invoke() },
    ) {
        private val heldKeys = mutableSetOf<Int>()
        init { filterTouchesWhenObscured = true }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val handled = super.onKeyDown(keyCode, event)
            if (handled && isFocused && isNativeClickActivationKey(keyCode) && heldKeys.add(keyCode)) {
                pause?.invoke(HELD_KEY, true)
            }
            return handled
        }

        override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
            if (isFocused && !event.isCanceled) {
                when (keyCode) {
                    KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> pause?.invoke(NAVIGATION_FOCUS, true)
                }
            }
            val handled = super.onKeyUp(keyCode, event)
            if (heldKeys.remove(keyCode) && heldKeys.isEmpty()) pause?.invoke(HELD_KEY, false)
            return handled
        }

        private fun releaseHeldKeys() {
            if (heldKeys.isEmpty()) return
            heldKeys.clear()
            pause?.invoke(HELD_KEY, false)
        }

        override fun onFocusChanged(focused: Boolean, direction: Int, rect: Rect?) {
            super.onFocusChanged(focused, direction, rect)
            if (!focused) releaseHeldKeys()
            // Ordinary directional traversal supplies the previous control's bounds.
            // Android may assign initial focus without any keyboard input.
            pause?.invoke(NAVIGATION_FOCUS, focused && rect != null)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus && heldKeys.isNotEmpty()) cancelPendingInputEvents()
        }

        override fun onCancelPendingInputEvents() {
            super.onCancelPendingInputEvents()
            releaseHeldKeys()
        }
    }
    private val actionTarget = NativeButtonTouchTarget(action)
    private val row = NoticeRow(context, label, actionTarget)
    private var actionLabel: String? = null
    private var retired = false
    private var startX = 0f
    private var downRawX = 0f
    private var startY = 0f
    private var dragging = false
    private var visualAnimator: ValueAnimator? = null
    private var entrancePending = false
    private var entranceFinished: (() -> Unit)? = null
    private var exitFinished: (() -> Unit)? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    override val acceptsNativeInput: Boolean get() = !retired && admitted?.invoke() == true
    val outerInsetPx: Int get() = dp(feedback.contentStartDp)

    init {
        filterTouchesWhenObscured = true
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(surface, LayoutParams(-1, -2))
        surface.addView(row, LayoutParams(-1, -2))
        bindAction(null)
        bindAppearance()
    }

    internal fun bindAction(label: CharSequence?) {
        actionLabel = label?.toString()
        actionTarget.visibility = if (label.isNullOrEmpty()) GONE else VISIBLE
        action.bind(actionLabel.orEmpty(), !label.isNullOrEmpty(), environment.colors.buttonPalette)
        requestLayout()
    }

    private fun textStyle(): NativeTextStyle {
        val style = environment.appearance.typography[NativeTypographyRole.BODY_MEDIUM]
        return NativeTextStyle(sizeSp = style.fontSize.value, lineHeightSp = style.lineHeight.value,
            weight = style.fontWeight?.weight ?: 400)
    }

    private fun surfaceStyle() = NativeSurfaceStyle(
        fillColor = feedback.fillColor(environment.colors, NativeFeedbackTone.INFO),
        cornerRadiusDp = feedback.cornerRadiusDp,
        elevationDp = feedback.tonalElevationDp,
        noise = true,
    )

    private fun bindAppearance() {
        surface.applyStyle(surfaceStyle())
        label.applyStyle(textStyle())
        label.applyPalette(environment.colors.pageControls)
        label.setTextColor(feedback.inkColor(environment.colors, NativeFeedbackTone.INFO))
        action.bindTypography(environment.appearance.buttons.text.labelStyle, environment.textDensity, environment.fontResolver)
        action.bind(actionLabel.orEmpty(), actionLabel != null, environment.colors.buttonPalette)
        row.setPaddingRelative(dp(feedback.contentStartDp), dp(feedback.contentVerticalInsetDp),
            dp(feedback.contentEndDp), dp(feedback.contentVerticalInsetDp))
        row.gap = dp(feedback.actionGapDp)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (retired) return
        environment = context.reverbUiEnvironment()
        bindAppearance()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (retired || !onFilterTouchEventForSecurity(event)) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) pause?.invoke(TOUCH, true)
        return try { super.dispatchTouchEvent(event) } finally {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                pause?.invoke(TOUCH, false)
                // A child may own UP/CANCEL after DOWN interrupted our returning swipe.
                if (!retired && !dragging && visualAnimator == null && translationX != 0f) returnFromSwipe()
            }
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopMotion()
                translationY = 0f
                alpha = 1f
                // Continue from the visible position if a cancelled swipe was returning.
                downRawX = event.rawX
                startX = event.rawX - translationX
                startY = event.rawY
                dragging = false
                finishEntrance()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.rawX - downRawX)
                if (dx > touchSlop && dx > abs(event.rawY - startY)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (retired) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (dragging) {
                translationX = event.rawX - startX
                alpha = (1f - abs(translationX) / width.coerceAtLeast(1)).coerceIn(0f, 1f)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging && abs(translationX) >= width / 2f) swipe?.invoke()
                else returnFromSwipe()
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                returnFromSwipe()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) pause?.invoke(ACCESSIBILITY, true)
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) pause?.invoke(ACCESSIBILITY, false)
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isDismissable = !retired
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (!retired && action == AccessibilityNodeInfo.ACTION_DISMISS) { swipe?.invoke(); return true }
        return super.performAccessibilityAction(action, arguments)
    }

    internal fun updateWindowFocusPause(hasWindowFocus: Boolean) {
        pause?.invoke(WINDOW, !hasWindowFocus)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateWindowFocusPause(hasWindowFocus)
        if (!hasWindowFocus) {
            if (exitFinished != null) finishVisualExit()
            else {
                stopMotion()
                translationX = 0f; translationY = 0f; alpha = 1f
                finishEntrance()
            }
        }
    }

    override fun onDetachedFromWindow() {
        finishVisualExit()
        super.onDetachedFromWindow()
        if (!retired) detached?.invoke()
    }

    internal fun retire() {
        if (retired) return
        retired = true
        entranceFinished = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_NONE
        clearFocus()
        admitted = null; performAction = null; pause = null; swipe = null; detached = null
        cancelPendingInputEvents()
        action.close()
    }

    internal fun prepareEntrance(finished: () -> Unit) {
        if (retired) return
        entranceFinished = finished
        entrancePending = ValueAnimator.areAnimatorsEnabled()
        if (entrancePending) alpha = 0f else finishEntrance()
    }

    private fun finishEntrance() {
        val finished = entranceFinished
        entranceFinished = null
        finished?.invoke()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (entrancePending && height > 0) {
            entrancePending = false
            translationY = height.toFloat() + outerInsetPx
            animateVisual(0f, 0f, 1f, 220L, ::finishEntrance)
        }
    }

    private fun returnFromSwipe() {
        animateVisual(0f, 0f, 1f, 190L)
    }

    internal fun animateExit(swiped: Boolean, finished: () -> Unit) {
        stopMotion()
        exitFinished = finished
        val endX = if (swiped && translationX != 0f) {
            if (translationX < 0f) -width.toFloat() else width.toFloat()
        } else translationX
        val endY = if (swiped) translationY else height.toFloat() + outerInsetPx
        animateVisual(endX, endY, 0f, 190L, ::finishVisualExit)
    }

    internal fun finishVisualExit() {
        entranceFinished = null
        stopMotion()
        val finished = exitFinished
        exitFinished = null
        finished?.invoke()
    }

    private fun stopMotion() {
        entrancePending = false
        visualAnimator?.let { animator ->
            visualAnimator = null
            animator.removeAllListeners()
            animator.removeAllUpdateListeners()
            animator.cancel()
        }
    }

    private fun animateVisual(x: Float, y: Float, opacity: Float, duration: Long, finished: (() -> Unit)? = null) {
        stopMotion()
        // The first onLayout callback has valid dimensions before View marks isLaidOut true.
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow || !hasWindowFocus() || width <= 0 || height <= 0) {
            translationX = x; translationY = y; alpha = opacity
            finished?.invoke()
            return
        }
        val startX = translationX
        val startY = translationY
        val startAlpha = alpha
        val animator = ValueAnimator.ofFloat(0f, 1f)
        visualAnimator = animator
        // Android applies the user's duration scale once. No app override or second scaling clock.
        animator.duration = duration
        animator.interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        animator.addUpdateListener {
            val fraction = it.animatedValue as Float
            translationX = startX + (x - startX) * fraction
            translationY = startY + (y - startY) * fraction
            alpha = startAlpha + (opacity - startAlpha) * fraction
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (visualAnimator !== animation) return
                visualAnimator = null
                translationX = x; translationY = y; alpha = opacity
                finished?.invoke()
            }
        })
        animator.start()
    }

    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    private companion object {
        const val TOUCH = 1
        const val ACCESSIBILITY = 2
        const val WINDOW = 4
        const val HELD_KEY = 8
        const val NAVIGATION_FOCUS = 16
    }
}

/** Stack the action when a long label or large font would squeeze the message. */
private class NoticeRow(context: Context, private val label: View, private val action: View) : ViewGroup(context) {
    var gap = 0
    private var stacked = false

    init { addView(label); addView(action) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val usable = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val actionVisible = action.visibility != GONE
        action.measure(MeasureSpec.makeMeasureSpec(usable, MeasureSpec.AT_MOST), unbounded)
        val actionWidth = if (actionVisible) action.measuredWidth + gap else 0
        label.measure(MeasureSpec.makeMeasureSpec((usable - actionWidth).coerceAtLeast(0), MeasureSpec.EXACTLY), unbounded)
        stacked = actionVisible && (action.measuredWidth > usable / 2 || (label as NativeText).lineCount > 2)
        if (stacked) label.measure(MeasureSpec.makeMeasureSpec(usable, MeasureSpec.EXACTLY), unbounded)
        val height = if (stacked) label.measuredHeight + action.measuredHeight
            else max(label.measuredHeight, if (actionVisible) action.measuredHeight else 0)
        setMeasuredDimension(width, resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val end = width - paddingRight
        val actionVisible = action.visibility != GONE
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val labelLeft = if (!stacked && rtl && actionVisible) paddingLeft + action.measuredWidth + gap else paddingLeft
        val bodyHeight = height - paddingTop - paddingBottom
        val labelTop = paddingTop + if (stacked) 0 else (bodyHeight - label.measuredHeight) / 2
        label.layout(labelLeft, labelTop, labelLeft + label.measuredWidth, labelTop + label.measuredHeight)
        if (actionVisible) {
            val actionLeft = if (rtl) paddingLeft else end - action.measuredWidth
            val actionTop = paddingTop + if (stacked) label.measuredHeight else (bodyHeight - action.measuredHeight) / 2
            action.layout(actionLeft, actionTop, actionLeft + action.measuredWidth, actionTop + action.measuredHeight)
        }
    }
}
