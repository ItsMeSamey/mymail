package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mcp.impl.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonInputPolicy
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.input.phase.NativeClickPhaseHost
import smallthingz.ui.input.phase.NativeClickPhaseNode
import smallthingz.ui.input.phase.NativePointerLayerShape
import smallthingz.ui.input.phase.NativeViewPointerHitLayout
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.NativeMergedRowAccessibilityHost
import smallthingz.ui.text.view.ParagraphView

/** One actual native window and its input/text leases. No operation authority lives here. */
internal class McpNativeSheet(private val anchor: View, title: String, onDismiss: () -> Unit) : AutoCloseable {
    private var environment = anchor.context.reverbUiEnvironment()
    private var closed = false
    private var shown = false
    private var priorWindowCallback: Window.Callback? = null
    private var ownedWindowCallback: Window.Callback? = null
    private val lifecycle = anchor.findViewTreeLifecycleOwner()?.lifecycle
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            cancelRetainedInput()
        }
    }
    private val clicks = mutableListOf<NativeClickPhaseNode>()
    private val leases = mutableListOf<AutoCloseable>()
    private val paragraphs = mutableListOf<Pair<ParagraphView, NativeTypographyRole>>()
    private val buttons = mutableListOf<Button>()
    private val icon = CloseIcon(anchor.context)
    val dialog = NativeActionSheet(
        anchor,
        environment.appearance.modals.actionSheetStyle(environment.textDensity, environment.fontResolver, environment.colors),
        title,
        { if (!closed) onDismiss() },
        NativeActionSheetIcon(icon, { cursor, node -> icon.bindAccessibility(cursor) { node(icon) } }, icon::setColor),
    )
    val context: Context get() = dialog.context
    val body = column()
    val actions = row()

    fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        clipToPadding = false
    }
    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        clipToPadding = false
    }
    fun paragraph(parent: LinearLayout, role: NativeTypographyRole = NativeTypographyRole.BODY_MEDIUM): ParagraphView {
        val value = ParagraphView(context, environment.appearance.typography[role], environment.textDensity,
            environment.fontResolver, environment.colors.onSurface)
        value.isScreenReaderFocusable = true
        paragraphs += value to role
        parent.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            val gap = (environment.appearance.modals.sheet.bodyGapDp * environment.textDensity.density).toInt()
            if (role == NativeTypographyRole.TITLE_SMALL) topMargin = gap
            bottomMargin = gap / 2
        })
        return value
    }
    fun button(parent: LinearLayout, label: String, filled: Boolean = false, action: () -> Unit): Button {
        check(!shown)
        val value = Button(label, filled, action)
        buttons += value
        parent.addView(NativeButtonTouchTarget(value.view), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return value
    }
    inner class Button internal constructor(private var label: String, filled: Boolean, private val action: () -> Unit) {
        private val recipe = if (filled) environment.appearance.buttons.filled else environment.appearance.buttons.neutralText
        private var enabled = true
        val view = NativeMaterialButtonView(context, recipe, environment.textDensity, environment.fontResolver,
            NativeButtonInputPolicy(inputRoot = { dialog.contentContext.inputRoot }, delayPressForParent = true)) {
            if (enabled && acceptsUserAction()) action()
        }.apply { filterTouchesWhenObscured = true }
        init { bind() }
        fun bind(enabled: Boolean = this.enabled, label: String = this.label) {
            this.enabled = enabled
            this.label = label
            view.bind(label, enabled && !closed, environment.colors.buttonPalette)
        }
        internal fun rebind() {
            view.bindTypography(recipe.labelStyle, environment.textDensity, environment.fontResolver)
            bind()
        }
    }
    fun rebindAppearance() {
        if (closed) return
        environment = context.reverbUiEnvironment()
        dialog.updateStyle(environment.appearance.modals.actionSheetStyle(
            environment.textDensity, environment.fontResolver, environment.colors))
        paragraphs.forEach { (view, role) ->
            view.setTypography(environment.appearance.typography[role], environment.textDensity, environment.fontResolver)
            view.animateTextColor(environment.colors.onSurface)
        }
        buttons.forEach { it.rebind() }
    }
    private fun acceptsUserAction(): Boolean = !closed && dialog.isShowing &&
        anchor.isAttachedToWindow && dialog.window?.decorView?.hasWindowFocus() == true &&
        anchor.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun cancelRetainedInput() {
        if (closed) return
        dialog.contentContext.inputRoot.cancelPointerInput()
        buttons.forEach { it.view.cancelInput() }
    }

    private fun guardWindowInput() {
        val window = requireNotNull(dialog.window)
        val original = requireNotNull(window.callback)
        val guard = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                val obscuredFlags = MotionEvent.FLAG_WINDOW_IS_OBSCURED or
                    (if (Build.VERSION.SDK_INT >= 29) MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED else 0)
                val obscured = event.flags and obscuredFlags != 0
                if (obscured || !acceptsUserAction()) {
                    // The phase root bypasses each child's Android touch filter. Cancel any retained
                    // DOWN path too, so an obscured UP cannot release a previously armed action.
                    cancelRetainedInput()
                    return true
                }
                return original.dispatchTouchEvent(event)
            }
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (!acceptsUserAction()) { cancelRetainedInput(); return true }
                return original.dispatchKeyEvent(event)
            }
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus) cancelRetainedInput()
                original.onWindowFocusChanged(hasFocus)
            }
        }
        priorWindowCallback = original
        ownedWindowCallback = guard
        window.callback = guard
        lifecycle?.addObserver(lifecycleObserver)
    }

    fun show() {
        if (closed || shown) return
        shown = true
        val host = dialog.contentContext
        val accessibility = host.accessibility
        fun sourceNode(view: View) = accessibility.sourceNode(view,
            if (view is NativeClickPhaseHost) 48f * environment.textDensity.density else 0f)
        fun bindText(view: View, mergedAncestor: Boolean = false) {
            if (view is ParagraphView) {
                view.isScreenReaderFocusable = !mergedAncestor
                leases += view.bindPlainTextAccessibility(accessibility.cursor, accessibility.geometry,
                    { sourceNode(view) }) { !closed && sourceNode(view).present }
            }
            if (view is NativeMergedRowAccessibilityHost) {
                leases += view.mergedRowAccessibility.bindSourceGeometry(accessibility.geometry, ::sourceNode) {
                    !closed && sourceNode(view).present
                }
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                bindText(view.getChildAt(index), mergedAncestor || view is NativeMergedRowAccessibilityHost)
            }
        }
        fun hit(view: View): NativeViewPointerHitLayout {
            val node = (view as? NativeClickPhaseHost)?.let {
                NativeClickPhaseNode(view, it.nativeClickEndpoint, host.interestedParent).also(clicks::add)
            }
            val children = if (view is ViewGroup) (view.childCount - 1 downTo 0).map { hit(view.getChildAt(it)) }
                else emptyList()
            return host.hit(view, node?.let(::listOf) ?: emptyList(), { children },
                clip = { point -> (view as? NativePointerLayerShape)?.containsPointerLayer(point.x, point.y) ?: true })
        }
        try {
            bindText(body)
            bindText(actions)
            dialog.setContent(body, actions, listOf(hit(body), hit(actions)), scrollable = true)
            guardWindowInput()
            dialog.show()
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
    }
    override fun close() {
        if (closed) return
        closed = true
        var failure: Throwable? = null
        fun release(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val first = failure
                if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
            }
        }
        // Retire the window's pointer paths before closing the leaves they reference.
        release(dialog::dismiss)
        release { lifecycle?.removeObserver(lifecycleObserver) }
        release {
            dialog.window?.let { window ->
                if (window.callback === ownedWindowCallback) window.callback = priorWindowCallback
            }
            ownedWindowCallback = null
            priorWindowCallback = null
        }
        clicks.forEach { release(it::cancel) }
        clicks.clear()
        leases.asReversed().forEach { release(it::close) }
        leases.clear()
        buttons.asReversed().forEach { release(it.view::close) }
        buttons.clear()
        paragraphs.clear()
        failure?.let { throw it }
    }
}

private class CloseIcon(context: Context) : NativeActionDescriptionView(context, context.getString(R.string.mcp_close)) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND }
    fun setColor(color: Int) { paint.color = color; invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = minOf(width, height) * .24f
        val x = width * .5f
        val y = height * .5f
        canvas.drawLine(x - radius, y - radius, x + radius, y + radius, paint)
        canvas.drawLine(x - radius, y + radius, x + radius, y - radius, paint)
    }
}
