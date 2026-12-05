package app.smallthings.email.legacy.ui.settings.account

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.Drawable
import android.text.method.LinkMovementMethod
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import java.util.function.Consumer
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground

/** Retains provider choices and preference drafts for the lifetime of the Fragment's dialog. */
class AccountCryptoPrompt(private val activity: Activity, private val title: String, private val onDismiss: Runnable) : AutoCloseable {
    private val light = AppCompatR.attr.isLightTheme
    private val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val choices = mutableListOf<SettingsActionRow>()
    private val toggles = mutableListOf<SettingsToggleRow>()
    private val bindColors = mutableListOf<() -> Unit>()
    private data class Action(val label: String, val run: Runnable)
    private var primary: Action? = null
    private var secondary: Action? = null
    private var window: PortableDialogWindow? = null
    private val lifecycle = (activity as LifecycleOwner).lifecycle
    private val observer = LifecycleEventObserver { _, event ->
        window?.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }
    private var closed = false
    val dialog: Dialog get() = checkNotNull(window).dialog
    private fun dark() = NativeSurfaceMaterial.isDark(activity, light)
    private fun acceptsInput() = !closed && window?.acceptsContentAction() == true

    fun addMessage(text: CharSequence, links: Boolean) {
        check(window == null && !closed)
        val message = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply {
            setLabel(text)
            if (links) movementMethod = LinkMovementMethod.getInstance()
            val density = resources.displayMetrics.density
            val horizontal = (16 * density).roundToInt()
            val vertical = (8 * density).roundToInt()
            setPaddingRelative(horizontal, vertical, horizontal, vertical)
        }
        if (links) bindColors += {
            message.setLinkTextColor(NativeSurfaceMaterial.color(activity, dark(), NativeSurfaceMaterial.FILLED_FILL))
        }
        body.addView(message, -1, -2)
    }

    fun addChoice(label: String, icon: Drawable?, selected: Boolean, onSelected: Runnable) {
        check(window == null && !closed)
        val row = SettingsActionRow(activity, light).apply {
            bind(label, null, icon) { if (acceptsInput()) onSelected.run() }
            isSelected = selected
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = selected
                }
            }
        }
        choices += row
        body.addView(row, -1, -2)
    }

    fun addToggle(label: String, checked: Boolean, onChanged: Consumer<Boolean>) {
        check(window == null && !closed)
        var current = checked
        val caption = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply { setLabel(label) }
        lateinit var row: SettingsToggleRow
        row = SettingsToggleRow(activity, caption, null, SettingsSwitchMark(activity, checked, darkTheme = dark())) { value ->
            if (acceptsInput()) {
                current = value
                row.bindToggle(value, true, dark())
                onChanged.accept(value)
            }
        }
        toggles += row
        bindColors += { row.bindToggle(current, true, dark()) }
        body.addView(row, -1, -2)
    }

    fun addAction(label: String, primary: Boolean, action: Runnable) {
        check(window == null && !closed)
        val entry = Action(label, action)
        if (primary) this.primary = entry else secondary = entry
    }

    fun build(): Dialog {
        check(window == null && !closed)
        choices.forEachIndexed { index, row -> row.setEdges(index == 0, index == choices.lastIndex) }
        fun bind() {
            body.background = settingsGroupBackground(activity, light)
            body.clipToOutline = true
            bindColors.forEach { it() }
        }
        bind()
        val slots = if (primary == null && secondary == null) SheetContentSlots(body, onEnvironmentChanged = ::bind)
            else SheetContentSlots.withWindowActions(body, ::bind)
        window = PortableDialogWindow(activity, activity.window, title, "", secondary?.label.orEmpty(), primary?.label, light,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = slots,
        ) { decision ->
            if (!closed) when (decision) {
                SheetDecision.PRIMARY -> primary?.run?.run()
                SheetDecision.SECONDARY -> secondary?.run?.run()
                SheetDecision.CANCEL -> onDismiss.run()
            }
        }
        lifecycle.addObserver(observer)
        window?.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        return dialog
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        toggles.forEach(SettingsToggleRow::close)
        window?.close()
    }
}
