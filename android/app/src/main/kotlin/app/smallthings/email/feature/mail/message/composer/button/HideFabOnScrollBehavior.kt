package app.smallthings.email.legacy.ui.fab

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.marginBottom
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.android.R as DesignSystemR
import app.smallthings.email.core.ui.nativeui.NativeNoticeHost
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.roundToInt
import org.smallthingz.ui.ToolbarIconAction

/** Keeps the compose action clear of native notices and hides it while scrolling down. */
class HideFabOnScrollBehavior(context: Context, attributes: AttributeSet) :
    CoordinatorLayout.Behavior<NativeComposeButton>(context, attributes) {
    private var hidden = false
    private var additionalHiddenOffset = 0
    private var childReference: WeakReference<NativeComposeButton>? = null

    override fun onAttachedToLayoutParams(lp: CoordinatorLayout.LayoutParams) {
        if (lp.dodgeInsetEdges == Gravity.NO_GRAVITY) lp.dodgeInsetEdges = Gravity.BOTTOM
        super.onAttachedToLayoutParams(lp)
    }

    override fun onDetachedFromLayoutParams() {
        childReference?.get()?.cancelInput()
        childReference = null
        super.onDetachedFromLayoutParams()
    }

    override fun onLayoutChild(parent: CoordinatorLayout, child: NativeComposeButton, layoutDirection: Int): Boolean {
        parent.onLayoutChild(child, layoutDirection)
        childReference = WeakReference(child)
        additionalHiddenOffset = parent.getDependencies(child)
            .filterIsInstance<NativeNoticeHost>()
            .filter { it.isShown }
            .maxOfOrNull { it.height + it.marginBottom } ?: 0
        child.moveToOffset(targetOffset(child), animate = false)
        return true
    }

    override fun onStartNestedScroll(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        directTargetChild: View,
        target: View,
        axes: Int,
        type: Int,
    ): Boolean = axes and ViewCompat.SCROLL_AXIS_VERTICAL != 0

    override fun onNestedScroll(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        target: View,
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        type: Int,
        consumed: IntArray,
    ) {
        if (dyConsumed > 0) setHidden(child, true)
        else if (dyConsumed < 0) setHidden(child, false)
    }

    override fun layoutDependsOn(parent: CoordinatorLayout, child: NativeComposeButton, dependency: View): Boolean =
        dependency is NativeNoticeHost

    override fun onDependentViewChanged(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        dependency: View,
    ): Boolean {
        if (dependency is NativeNoticeHost) {
            additionalHiddenOffset = if (dependency.isShown) dependency.height + dependency.marginBottom else 0
            if (hidden) {
                child.moveToOffset(targetOffset(child), animate = false)
            }
        }
        return false
    }

    override fun onDependentViewRemoved(parent: CoordinatorLayout, child: NativeComposeButton, dependency: View) {
        if (dependency is NativeNoticeHost) {
            additionalHiddenOffset = 0
            if (hidden) {
                child.moveToOffset(targetOffset(child), animate = false)
            }
        }
        super.onDependentViewRemoved(parent, child, dependency)
    }

    private fun targetOffset(child: NativeComposeButton): Float =
        if (hidden) (child.height + child.marginBottom + additionalHiddenOffset).toFloat() + max(0f, child.elevation)
        else 0f

    private fun setHidden(child: NativeComposeButton, next: Boolean) {
        if (hidden == next) return
        hidden = next
        child.moveToOffset(targetOffset(child), animate = true)
    }
}

/** The familiar 56dp compose action, rendered and operated by the native button library. */
class NativeComposeButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs), AutoCloseable {
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private var initialized = false
    private var targetOffset = 0f
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) cancelInput()
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }
    private val surface = GradientDrawable()
    private val button = ToolbarIconAction(context, null, "", androidx.appcompat.R.attr.isLightTheme)
    private val edit = requireNotNull(ContextCompat.getDrawable(context, DesignSystemR.drawable.ic_edit))

    init {
        // The native leaf supplies one button accessibility node and owns keyboard/pointer input.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        button.bindGlyph(edit, 24f)
        button.background = surface
        button.clipToOutline = true
        addView(button, LayoutParams(sizePx(), sizePx()))
        initialized = true
        bindAppearance()
    }

    private fun sizePx(): Int = (56f * resources.displayMetrics.density).roundToInt()

    private fun bindAppearance() {
        if (closed) return
        val density = resources.displayMetrics.density
        val palette = context.nativeSemanticPalette()
        elevation = 6f * density
        surface.cornerRadius = 16f * density
        surface.setColor(if (isEnabled) palette.primaryContainer else ColorUtils.setAlphaComponent(palette.onSurface, 31))
        button.bindInk(if (isEnabled) palette.onPrimaryContainer else palette.onSurface)
        button.contentDescription = contentDescription ?: context.getString(R.string.compose_action)
        button.bindAction(isEnabled) {
            if (!closed && isEnabled && isShown && hasWindowFocus()) performClick()
        }
        button.layoutParams = LayoutParams(sizePx(), sizePx())
    }

    fun cancelInput() {
        button.cancelInput()
        animate().cancel()
        translationY = targetOffset
    }

    /** Keep the destination when focus/lifecycle changes cancel an in-flight scroll animation. */
    fun moveToOffset(offset: Float, animate: Boolean) {
        if (closed) return
        targetOffset = offset
        this.animate().cancel()
        button.cancelInput()
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !isLaidOut || !hasWindowFocus()) {
            translationY = offset
        } else {
            this.animate().translationY(offset)
                .setDuration(resources.getInteger(android.R.integer.config_shortAnimTime).toLong())
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (initialized) bindAppearance()
    }

    override fun setContentDescription(description: CharSequence?) {
        super.setContentDescription(description)
        if (initialized && !closed) {
            button.contentDescription = description ?: context.getString(R.string.compose_action)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (initialized && visibility != View.VISIBLE) cancelInput()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (initialized && !hasWindowFocus) cancelInput()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (initialized && visibility != View.VISIBLE) cancelInput()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val current = findViewTreeLifecycleOwner()?.lifecycle
        if (current !== lifecycle) {
            lifecycle?.removeObserver(observer)
            lifecycle = current
            current?.addObserver(observer)
        }
        bindAppearance()
    }

    override fun onDetachedFromWindow() {
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelInput()
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle?.removeObserver(observer)
        lifecycle = null
        animate().cancel()
        button.cancelInput()
        button.bindAction(false) {}
        setOnClickListener(null)
    }
}
