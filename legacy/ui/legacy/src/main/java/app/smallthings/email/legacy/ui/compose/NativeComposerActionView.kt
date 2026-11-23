package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignSystemR
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView

/**
 * XML-facing action identity around an actual native button. Existing presenters keep installing
 * their View listener on this wrapper; the native button delivers that exact view and resource ID.
 */
class NativeComposerActionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var button: NativeMaterialButtonView? = null
    private var ownerLifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY
        ) {
            button?.cancelInput()
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        buildControl()
    }

    private fun buildControl() {
        if (button != null) return
        removeAllViews()
        val ui = context.reverbUiEnvironment()
        val recipe = if (id == R.id.quoted_text_show) ui.appearance.buttons.neutralText else ui.appearance.buttons.raisedIcon
        val control = object : NativeMaterialButtonView(
            context, recipe, ui.textDensity, ui.fontResolver,
            onClick = {
                // Keep source listeners and their view-ID dispatch authoritative.
                with(this@NativeComposerActionView) {
                    if (isEnabled && isShown && hasWindowFocus()) performClick()
                }
            },
        ) {
            override fun onFocusChanged(focused: Boolean, direction: Int, rect: Rect?) {
                super.onFocusChanged(focused, direction, rect)
                if (!focused) cancelInput()
            }
        }
        if (id != R.id.quoted_text_show) {
            val icon = if (id == R.id.quoted_text_edit) DesignSystemR.drawable.ic_edit else DesignSystemR.drawable.ic_close
            control.setLeadingIcon(ContextCompat.getDrawable(context, icon))
            control.contentDescription = contentDescription
        }
        button = control
        addView(
            NativeButtonTouchTarget(control),
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        bindAppearance()
    }

    private fun bindAppearance() {
        val control = button ?: return
        val ui = context.reverbUiEnvironment()
        control.bindTypography(ui.textDensity, ui.fontResolver)
        val label = if (id == R.id.quoted_text_show) {
            context.getString(R.string.message_compose_show_quoted_text_action)
        } else {
            ""
        }
        control.bind(label, isEnabled, ui.colors.buttonPalette)
        if (label.isEmpty()) control.contentDescription = contentDescription
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        buildControl()
        bindAppearance()
        val next = findViewTreeLifecycleOwner()?.lifecycle
        if (next !== ownerLifecycle) {
            ownerLifecycle?.removeObserver(lifecycleObserver)
            ownerLifecycle = next
            next?.addObserver(lifecycleObserver)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) button?.cancelInput()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) button?.cancelInput()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE || !isShown) button?.cancelInput()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onDetachedFromWindow() {
        // These controls hold no editor/model state; release input/animation owners on retirement.
        // A later reattachment creates only the button renderer, preserving this source action View.
        ownerLifecycle?.removeObserver(lifecycleObserver)
        ownerLifecycle = null
        button?.close()
        button = null
        super.onDetachedFromWindow()
    }
}
