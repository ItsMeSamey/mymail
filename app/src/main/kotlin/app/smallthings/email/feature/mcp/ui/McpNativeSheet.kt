package app.smallthings.email.feature.mcp.ui

import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import android.widget.TextView
import android.view.accessibility.AccessibilityNodeInfo

import android.content.Context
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
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MaterialActionButton

/** One actual native window and its input/text leases. No operation authority lives here. */
internal class McpNativeSheet(private val anchor: View, title: String, onDismiss: () -> Unit) : AutoCloseable {
    private var dark = anchor.context.nativeThemeIsDark()
    private var closed = false
    private var shown = false
    private var priorWindowCallback: Window.Callback? = null
    private var ownedWindowCallback: Window.Callback? = null
    private val lifecycle = anchor.findViewTreeLifecycleOwner()?.lifecycle
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        windowOwner.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
            cancelRetainedInput()
        }
    }
    private val buttons = mutableListOf<Button>()
    private val paragraphs = mutableListOf<MailParagraph>()
    private val actionRows = linkedMapOf<LinearLayout, MutableList<MaterialActionButton>>()
    val context: Context get() = anchor.context
    val body = column()
    val actions = row()
    private val windowOwner: PortableDialogWindow = PortableDialogWindow(
        context, requireNotNull(context.findActivity()).window, title, "", "", null,
        androidx.appcompat.R.attr.isLightTheme, edge = NativeSheetEdge.BOTTOM,
        takeover = ((anchor.rootView.findViewTreeLifecycleOwner() as? ReverbSheetWindowOwner)
            ?: context.findActivity() as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots(body, actions),
    ) { decision -> if (!closed && decision == SheetDecision.CANCEL) onDismiss() }
    val dialog get() = windowOwner.dialog
    private val inspection = WindowTextInspection(requireNotNull(dialog.window).decorView) {
        !closed && dialog.isShowing
    }

    fun setDismissalAdmission(allowed: () -> Boolean) = windowOwner.setDismissalAdmission(allowed)
    fun refreshDismissalAdmission() = windowOwner.refreshDismissalAdmission()

    fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        clipToPadding = false
    }
    fun row(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        clipToPadding = false
    }
    fun paragraph(parent: LinearLayout, role: MailParagraphRole = MailParagraphRole.BODY_MEDIUM): MailParagraph {
        val value = object : MailParagraph(context, role, context.mailParagraphColors().onSurface) {
            override fun addExtraDataToAccessibilityNodeInfo(
                info: AccessibilityNodeInfo, key: String, args: android.os.Bundle?,
            ) {
                if (key != AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY) {
                    super.addExtraDataToAccessibilityNodeInfo(info, key, args)
                    return
                }
                val start = args?.getInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, -1) ?: -1
                val lengthKey = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH
                val length = args?.getInt(lengthKey, 0) ?: 0
                if (start !in text.indices || length <= 0 || !isAttachedToWindow) return
                val maximum = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_MAX_LENGTH
                val bounded = if (length <= maximum) args else android.os.Bundle(args).apply { putInt(lengthKey, maximum) }
                super.addExtraDataToAccessibilityNodeInfo(info, key, bounded)
                inspection.clipCharacterLocations(this, info, key)
            }
        }
        value.isScreenReaderFocusable = true
        paragraphs += value
        parent.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            val gap = (12 * context.resources.displayMetrics.density).toInt()
            if (role == MailParagraphRole.TITLE_SMALL) topMargin = gap
            bottomMargin = gap / 2
        })
        return value
    }
    fun button(parent: LinearLayout, label: String, filled: Boolean = false, action: () -> Unit): Button {
        check(!shown)
        val value = Button(label, filled, action)
        buttons += value
        actionRows.getOrPut(parent) { mutableListOf() }.add(value.view)
        return value
    }
    inner class Button internal constructor(private var label: String, filled: Boolean, private val action: () -> Unit) {
        private var enabled = true
        val view = MaterialActionButton(context,
            if (filled) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.NEUTRAL_TEXT) {
            if (enabled && acceptsUserAction()) action()
        }.apply { filterTouchesWhenObscured = true }
        init { bind() }
        fun bind(enabled: Boolean = this.enabled, label: String = this.label) {
            this.enabled = enabled
            this.label = label
            view.bind(label, enabled && !closed, dark)
        }
        internal fun rebind() {
            bind()
        }
    }
    fun rebindAppearance() {
        if (closed) return
        dark = context.nativeThemeIsDark()
        windowOwner.rebindEnvironment()
        val ink = context.mailParagraphColors().onSurface
        paragraphs.forEach { it.animateTextColor(ink) }
        buttons.forEach { it.rebind() }
    }
    private fun acceptsUserAction(): Boolean = !closed && windowOwner.acceptsContentAction() &&
        anchor.isAttachedToWindow && dialog.window?.decorView?.hasWindowFocus() == true &&
        anchor.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun cancelRetainedInput() {
        if (closed) return
        dialog.window?.decorView?.cancelPendingInputEvents()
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
        try {
            actionRows.forEach { (parent, controls) ->
                parent.addView(McpActionRow(context, controls),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            actionRows.clear()
            guardWindowInput()
            dialog.show()
            windowOwner.setOwnerResumed(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true)
            fun bindTree(view: View) {
                if (view is TextView || view is MaterialActionButton) inspection.bind(view)
                if (view is ViewGroup) for (i in 0 until view.childCount) bindTree(view.getChildAt(i))
            }
            bindTree(requireNotNull(dialog.window).decorView)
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
        release(inspection::close)
        release(windowOwner::close)
        release { if (dialog.isShowing) dialog.dismiss() }
        release { lifecycle?.removeObserver(lifecycleObserver) }
        release {
            dialog.window?.let { window ->
                if (window.callback === ownedWindowCallback) window.callback = priorWindowCallback
            }
            ownedWindowCallback = null
            priorWindowCallback = null
        }
        buttons.asReversed().forEach { release(it.view::close) }
        buttons.clear()
        actionRows.clear()
        paragraphs.clear()
        failure?.let { throw it }
    }
}

/** Measures the translated labels before choosing an inline or stacked action layout. */
private class McpActionRow(context: Context, private val buttons: List<MaterialActionButton>) : LinearLayout(context) {
    private val gap = (4 * resources.displayMetrics.density).toInt()

    init {
        gravity = android.view.Gravity.END
        buttons.forEach { addView(it, LayoutParams(-2, -2)) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val preferred = buttons.sumOf { button ->
            button.measure(unbounded, unbounded)
            button.measuredWidth
        } + gap * (buttons.size - 1)
        val stacked = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && preferred > available
        orientation = if (stacked) VERTICAL else HORIZONTAL
        buttons.forEachIndexed { index, button ->
            val params = button.layoutParams as LayoutParams
            params.width = if (stacked || buttons.size == 1) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
            params.marginStart = if (!stacked && index > 0) gap else 0
            params.topMargin = if (stacked && index > 0) gap else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
