package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.ui.AccountFrames
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion.Scalar
import app.smallthings.email.compat.feature.account.common.ui.AndroidAccountFrameClock
import app.smallthings.email.compat.feature.account.common.ui.bindAccountStatusTypography
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.UiPermissionState
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsActionRow

/** Retains both native footer controls; only the current action owns input during a crossfade. */
internal class NativePermissionActions(context: Context, next: View, skip: View) :
    FrameLayout(context), AutoCloseable {
    private val nextGate = ActionGate(context, next)
    private val skipGate = ActionGate(context, skip)
    private val motion = PermissionActionMotion()
    private val frames = AccountFrames(AndroidAccountFrameClock(context), { motion.running && canAnimateTransition() }) { time, scale ->
        if (canAnimateTransition()) {
            motion.frame(time, scale)
            publish()
        } else settle()
    }
    private var owner: LifecycleOwner? = null
    private var closed = false
    private var ready = false
    private var attached = false
    private var restoreActionFocus = false
    private val observer = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = updateAdmission()
        override fun onStop(owner: LifecycleOwner) = updateAdmission()
        override fun onDestroy(owner: LifecycleOwner) = updateAdmission()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(nextGate, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(skipGate, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        ready = true
        publish()
    }

    fun showNext(value: Boolean) {
        if (closed) return
        val hadFocus = nextGate.hasFocus() || skipGate.hasFocus()
        val changed = motion.target != value
        motion.target(value, canAnimateTransition() && frames.durationScale > 0f)
        updateAdmission()
        publish()
        if (changed && hadFocus) activeGate()?.requestActionFocus()
        frames.request()
    }

    /** Also guards programmatic/virtual-accessibility clicks that bypass ancestor dispatch. */
    fun canActivate(next: Boolean): Boolean =
        !closed && motion.target == next && canAnimateTransition()

    private fun canAnimateTransition(): Boolean = !closed && attached && isAttachedToWindow && isShown &&
        windowVisibility == VISIBLE &&
        (owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)

    private fun activeGate(): ActionGate? = when (motion.target) {
        true -> nextGate
        false -> skipGate
        null -> null
    }

    private fun updateAdmission() {
        if (!ready) return
        val active = canAnimateTransition()
        if (!active && (nextGate.hasFocus() || skipGate.hasFocus())) restoreActionFocus = true
        nextGate.admit(active && motion.target == true)
        skipGate.admit(active && motion.target == false)
        activeGate()?.bringToFront()
        if (!active) settle()
        else if (restoreActionFocus) {
            restoreActionFocus = false
            val focused = rootView.findFocus()
            if (focused == null || focused === rootView || focused === this ||
                focused === nextGate.findFocus() || focused === skipGate.findFocus()) {
                activeGate()?.requestActionFocus()
            }
        }
    }

    private fun publish() {
        nextGate.alpha = motion.nextAlpha.coerceIn(0f, 1f)
        skipGate.alpha = motion.skipAlpha.coerceIn(0f, 1f)
        nextGate.visibility = if (motion.target == true || motion.running) VISIBLE else GONE
        skipGate.visibility = if (motion.target == false || motion.running) VISIBLE else GONE
    }

    private fun settle() {
        frames.cancel()
        motion.settle()
        publish()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        attached = true
        owner = findViewTreeLifecycleOwner()
        owner?.lifecycle?.addObserver(observer)
        updateAdmission()
    }

    override fun onDetachedFromWindow() {
        if (nextGate.hasFocus() || skipGate.hasFocus()) restoreActionFocus = true
        attached = false
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        nextGate.admit(false)
        skipGate.admit(false)
        settle()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) updateAdmission()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) updateAdmission()
    }

    override fun close() {
        if (closed) return
        closed = true
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        updateAdmission()
    }
}

/** Default Crossfade tween; the pinned native transition retains raw velocity on reversal. */
internal class PermissionActionMotion {
    private val next = Scalar(0f)
    private val skip = Scalar(0f)
    private var lastFrame: Long? = null
    private var playTime = 0L
    var target: Boolean? = null
        private set
    val running get() = next.running || skip.running
    val nextAlpha get() = next.value
    val skipAlpha get() = skip.value

    fun target(value: Boolean, animate: Boolean) {
        if (target == value) return
        val initial = target == null
        target = value
        if (initial || !animate) {
            settle()
            return
        }
        next.target(if (value) 1f else 0f, playTime, duration = 300)
        skip.target(if (value) 0f else 1f, playTime, duration = 300)
    }

    fun frame(time: Long, scale: Float) {
        if (!running) return
        val previous = lastFrame
        lastFrame = time
        if (scale > 0f && previous != null) {
            playTime += ((time - previous).coerceAtLeast(0L) / scale.toDouble()).roundToLong()
        }
        next.frame(playTime, scale <= 0f)
        skip.frame(playTime, scale <= 0f)
        if (!running) { lastFrame = null; playTime = 0L }
    }

    fun settle() {
        next.snap(if (target == true) 1f else 0f)
        skip.snap(if (target == false) 1f else 0f)
        lastFrame = null
        playTime = 0L
    }


}

/** Ends input sequences at authority changes, without dimming the outgoing native control. */
private class ActionGate(context: Context, private val action: View) : FrameLayout(context) {
    private var admitted = false
    private var gesture = false
    private var key: Int? = null
    private val originalFocusable = action.isFocusable
    private val originalTouchFocusable = action.isFocusableInTouchMode
    private val originalAccessibility = action.importantForAccessibility

    init { addView(action, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    fun admit(value: Boolean) {
        if (admitted != value || !value) {
            admitted = value
            if (gesture) {
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            gesture = false
            key = null
            action.cancelPendingInputEvents()
            action.isPressed = false
            action.clearFocus()
        }
        // PermissionStyle.refresh() rebinds native button flags before every state rebind.
        action.isFocusable = value && originalFocusable
        action.isFocusableInTouchMode = value && originalTouchFocusable
        action.importantForAccessibility = if (value) originalAccessibility else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun requestActionFocus() { if (admitted) action.requestFocus() }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!admitted) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) gesture = true
        if (!gesture) return true
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) gesture = false
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!admitted) return false
        if (event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_DPAD_CENTER &&
            event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER && event.keyCode != KeyEvent.KEYCODE_SPACE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) key = event.keyCode
        if (event.action == KeyEvent.ACTION_UP && key != event.keyCode) return true
        val handled = super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) key = null
        return handled
    }
}

/** The row only renders platform permission state supplied by the retained ViewModel. */
internal class PermissionBox(
    private val context: Context,
    private val style: PermissionStyle,
    private val title: Int,
    private val description: Int,
    icon: Int,
    private val action: () -> Unit,
) : AutoCloseable {
    private var closed = false
    private var state = UiPermissionState.Unknown
    private val trailing = ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val glyph = context.getDrawable(icon)?.mutate()
    val view = SettingsActionRow(context, AppCompatR.attr.isLightTheme).apply {
        setAccessory(trailing, FrameLayout.LayoutParams(style.dp(24), style.dp(24)))
    }

    fun bind(next: UiPermissionState) {
        state = next
        val granted = next == UiPermissionState.Granted
        trailing.setImageResource(if (granted) R.drawable.onboarding_permissions_check
            else R.drawable.onboarding_permissions_request)
        trailing.setColorFilter(if (granted) style.colors.primary else style.colors.onSurfaceVariant)
        val status = context.getString(if (granted) R.string.onboarding_permissions_status_allowed
            else if (next == UiPermissionState.Denied) R.string.onboarding_permissions_status_not_allowed
            else R.string.onboarding_permissions_status_optional)
        val label = context.getString(title)
        val summary = context.getString(description)
        view.bind(label, summary, glyph, if (!closed && !granted) action else null)
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        view.contentDescription = "$label, $summary"
        androidx.core.view.ViewCompat.setScreenReaderFocusable(view, true)
        androidx.core.view.ViewCompat.setStateDescription(view, status)
        if (!granted && !closed) {
            androidx.core.view.ViewCompat.replaceAccessibilityAction(view,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                context.getString(R.string.onboarding_permissions_allow_button)) { _, _ ->
                view.performClick()
            }
        } else {
            androidx.core.view.ViewCompat.removeAccessibilityAction(view, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }

    }

    override fun close() {
        if (closed) return
        closed = true
        view.cancelPendingInputEvents()
        bind(state)
    }
}

/** One appearance per retained page; colors can be rebound without replacing controls. */
internal class PermissionStyle(private val context: Context) : AutoCloseable {
    val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    val palette get() = NativeReaderPalette.resolve(context, dark)
    val colors get() = NativeSemanticPalette.resolve(context, dark)
    private val labels = mutableListOf<NativeRichTextView>()
    private val buttons = mutableListOf<Pair<MaterialActionButton, String>>()
    private var closed = false

    fun dp(value: Number) = (value.toFloat() * context.resources.displayMetrics.density).roundToInt()

    fun heading(value: String) = NativeRichTextView(context).apply {
        text = value
        isAccessibilityHeading = true
        labels += this
    }

    fun button(label: String, filled: Boolean, action: () -> Unit) = MaterialActionButton(
        context = context,
        role = if (filled) MaterialActionButton.Role.FOOTER_CONTINUE else MaterialActionButton.Role.FOOTER_BACK,
        onActivate = action,
    ).apply {
        bind(label, true, dark)
        buttons += this to label
    }

    fun refresh() {
        if (closed) return
        labels.forEach { label ->
            label.bindAccountStatusTypography()
            label.setTextColor(colors.onSurface)
        }
        buttons.forEach { (button, label) ->
            button.bind(label, true, dark)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        buttons.forEach { (button, _) -> button.close() }
    }
}
