package app.smallthings.email.legacy.ui.fab

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignSystemR
import smallthingz.ui.components.NativeMaterialButtonView
import kotlin.math.roundToInt

/** The familiar 56dp compose action, rendered and operated by the native button library. */
class NativeComposeButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private var initialized = false
    private var targetOffset = 0f
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) cancelInput()
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }
    private val recipe = ui.appearance.buttons.filled.let { filled ->
        filled.copy(
            surface = filled.surface.copy(
                horizontalPaddingDp = 0,
                verticalPaddingDp = 0,
                minimumWidthDp = 56,
                minimumHeightDp = 56,
                iconSizeDp = 24,
                iconGapDp = 0,
                radiusDp = 16f,
                assignedSize = true,
                showLabel = false,
            ),
        )
    }
    private val button = NativeMaterialButtonView(
        context, recipe, ui.textDensity, ui.fontResolver,
    ) { if (!closed && isEnabled && isShown) performClick() }

    init {
        // The native leaf supplies one button accessibility node and owns keyboard/pointer input.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        clipChildren = false
        clipToPadding = false
        button.setLeadingIcon(ContextCompat.getDrawable(context, DesignSystemR.drawable.ic_edit)?.mutate())
        addView(button, LayoutParams(sizePx(), sizePx()))
        initialized = true
        bindAppearance()
    }

    private fun sizePx(): Int = (56f * ui.textDensity.density).roundToInt()

    private fun bindAppearance() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        // Keep the floating host above the later-declared scrolling sibling. The native leaf paints its shadow.
        elevation = 6f * ui.textDensity.density
        button.bindTypography(ui.textDensity, ui.fontResolver)
        button.contentDescription = contentDescription ?: context.getString(R.string.compose_action)
        button.bind(
            text = "",
            enabled = isEnabled,
            palette = ui.colors.buttonPalette.copy(
                accent = ui.colors.primaryContainer,
                onAccent = ui.colors.onPrimaryContainer,
            ),
        )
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
        button.close()
        setOnClickListener(null)
    }
}
