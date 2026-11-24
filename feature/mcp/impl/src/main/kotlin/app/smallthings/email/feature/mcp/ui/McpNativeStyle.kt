package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.View
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt
import java.util.IdentityHashMap

/** Retained controls for one actual window; rebinding changes palette, never ownership or drafts. */
internal class McpNativeStyle(
    val context: Context,
    environment: ReverbUiEnvironment,
) : AutoCloseable {
    var environment = environment
        private set
    private val bindings = IdentityHashMap<android.view.View, (ReverbUiEnvironment) -> Unit>()
    private val controls = mutableListOf<AutoCloseable>()
    private var closed = false

    fun dp(value: Int) = (value * environment.textDensity.density).roundToInt()

    fun text(value: String, secondary: Boolean = false, heading: Boolean = false): ParagraphView {
        val initial = environment
        fun style(env: ReverbUiEnvironment) =
            if (heading) env.appearance.settingsSelectors.sectionTitle
            else env.appearance.typography[NativeTypographyRole.BODY_MEDIUM]
        fun ink(env: ReverbUiEnvironment) = if (secondary) env.colors.onSurfaceVariant else env.colors.onSurface
        return ParagraphView(context, style(initial), initial.textDensity, initial.fontResolver, ink(initial)).also { view ->
            view.setText(value)
            if (heading) ViewCompat.setAccessibilityHeading(view, true)
            bindings[view] = { env ->
                view.setTypography(style(env), env.textDensity, env.fontResolver)
                view.animateTextColor(ink(env))
            }
        }
    }

    fun group(): NativeGroupLayout =
        environment.appearance.groupSurfaces.settingsGroup.create(context).also { group ->
            bindings[group] = { env -> env.appearance.groupSurfaces.settingsGroup.bind(group, env.colors) }
            environment.appearance.groupSurfaces.settingsGroup.bind(group, environment.colors)
        }

    fun row(title: String, detail: String? = null): NativeSettingsRow =
        NativeSettingsRow(context, environment.colors.settingsControls).also { row ->
            row.filterTouchesWhenObscured = true
            row.bind(title, detail = detail)
            bindings[row] = { row.applyPalette(it.colors.settingsControls) }
        }

    fun toggle(title: String, detail: String?, onChange: (Boolean) -> Unit): McpToggle {
        val titleView = text(title)
        val detailView = detail?.let { text(it, secondary = true) }
        val switch = NativeMaterialSwitchView(context, environment.colors.switchPalette)
        lateinit var row: NativeToggleRow
        row = NativeToggleRow(context, titleView, detailView, switch, onChanged = { checked ->
            if (row.mcpInputAllowed()) onChange(checked)
        })
        row.filterTouchesWhenObscured = true
        val toggle = McpToggle(row, titleView, detailView)
        bindings[row] = { env ->
            row.bindToggle(toggle.checked, toggle.enabled, env.textDensity.density,
                env.colors.settingsControls.content, env.colors.switchPalette)
        }
        controls += row
        return toggle
    }

    fun button(label: String, primary: Boolean, onClick: () -> Unit): McpButton {
        val env = environment
        lateinit var button: NativeMaterialButtonView
        button = NativeMaterialButtonView(context,
            if (primary) env.appearance.buttons.filled else env.appearance.buttons.neutralText,
            env.textDensity, env.fontResolver, onClick = { if (button.mcpInputAllowed()) onClick() })
        button.filterTouchesWhenObscured = true
        val control = McpButton(button, NativeButtonTouchTarget(button), label)
        bindings[button] = {
            button.bindTypography(it.textDensity, it.fontResolver)
            button.bind(control.label, control.enabled, it.colors.buttonPalette)
        }
        button.bind(label, true, env.colors.buttonPalette)
        controls += button
        return control
    }

    fun own(control: AutoCloseable) { controls += control }

    fun bind(next: ReverbUiEnvironment) {
        if (closed || environment === next) return
        environment = next
        bindings.values.toList().forEach { it(next) }
    }

    fun bind(toggle: McpToggle, checked: Boolean, enabled: Boolean) {
        toggle.checked = checked
        toggle.enabled = enabled
        val env = environment
        toggle.view.bindToggle(checked, enabled, env.textDensity.density,
            env.colors.settingsControls.content, env.colors.switchPalette)
    }

    fun bind(button: McpButton, enabled: Boolean, label: String = button.label) {
        button.enabled = enabled
        button.label = label
        button.button.bind(label, enabled, environment.colors.buttonPalette)
    }

    fun forget(view: android.view.View) {
        if (view is ViewGroup) for (index in 0 until view.childCount) forget(view.getChildAt(index))
        bindings.remove(view)
        if (view is NativeSettingsRow) view.bind("", onClick = null)
        if (view is AutoCloseable && controls.remove(view)) view.close()
    }

    /** Retire presses without replacing retained controls or their edited values. */
    fun cancelInput() {
        if (closed) return
        controls.forEach { control ->
            if (control is NativeMaterialButtonView) control.cancelInput()
            if (control is ReverbSegmentedTouchTarget) control.cancelInput()
            if (control is android.view.View) {
                control.cancelPendingInputEvents()
                val now = SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                try { control.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
        }
        bindings.keys.toList().forEach { it.cancelPendingInputEvents() }
    }

    override fun close() {
        if (closed) return
        cancelInput()
        closed = true
        bindings.clear()
        var failure: Throwable? = null
        controls.asReversed().forEach {
            try { it.close() } catch (error: Throwable) {
                if (failure == null) failure = error else if (failure !== error) failure!!.addSuppressed(error)
            }
        }
        controls.clear()
        failure?.let { throw it }
    }
}

internal class McpToggle(
    val view: NativeToggleRow,
    val title: ParagraphView,
    val detail: ParagraphView?,
    var checked: Boolean = false,
    var enabled: Boolean = true,
)

internal class McpButton(
    val button: NativeMaterialButtonView,
    val view: NativeButtonTouchTarget,
    var label: String,
    var enabled: Boolean = true,
)

internal fun NativeGroupLayout.addMcpRow(view: android.view.View, divider: Boolean = pointerContent.childCount > 0) {
    addRow(view, NativeGroupLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        dividerTop = divider
    })
}

internal fun NativeSettingsRow.bindMcpAction(title: String, detail: String?, value: String? = null, onClick: () -> Unit) {
    bind(title, detail = detail, value = value, onClick = { if (mcpInputAllowed()) onClick() })
}

private fun View.mcpInputAllowed(): Boolean = isAttachedToWindow && isShown && isEnabled && hasWindowFocus() &&
    findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
