package app.smallthings.email.legacy.ui.settings.general

import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.MultiSelectListPreference
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground

/** A retained editor for compound choices with explicit confirmation. */
internal class ReverbPreferenceSheet(
    anchor: View,
    private val preference: MultiSelectListPreference,
    restoredDraft: Set<String>?,
    restoredMultiChanged: Boolean,
    private val onMultiChanged: () -> Unit,
    private val onDraftChanged: (Set<String>) -> Unit,
    private val onClosed: () -> Unit,
) : AutoCloseable {
    private val activity = requireNotNull(anchor.context.findActivity())
    private val lifecycle = (activity as LifecycleOwner).lifecycle
    private val light = AppCompatR.attr.isLightTheme
    private val values = preference.entryValues.map(CharSequence::toString)
    private val labels = preference.entries.map(CharSequence::toString)
    private val pending = (restoredDraft ?: preference.values).filterTo(linkedSetOf()) { it in values }
    private var closed = false
    private var multiChanged = restoredMultiChanged
    private val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
    private val toggles = mutableListOf<Pair<String, SettingsToggleRow>>()
    private lateinit var window: PortableDialogWindow
    private val observer = LifecycleEventObserver { _, event ->
        window.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }

    init {
        require(labels.size == values.size)
        values.forEachIndexed { index, id ->
            val label = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply { setLabel(labels[index]) }
            val row = SettingsToggleRow(activity, label, null, SettingsSwitchMark(activity, id in pending, darkTheme = activity.nativeThemeIsDark())) { checked ->
                if (!closed && window.acceptsContentAction() && preference.isEnabled) {
                    val changed = if (checked) pending.add(id) else pending.remove(id)
                    if (changed) {
                        multiChanged = true
                        onMultiChanged()
                    }
                    onDraftChanged(pending.toSet())
                    refresh()
                }
            }
            row.filterTouchesWhenObscured = true
            toggles += id to row
            group.addView(row)
        }
        val slots = SheetContentSlots.withWindowActions(group, ::refresh) { preference.isEnabled }
        val title = preference.dialogTitle?.toString() ?: preference.title.toString()
        window = PortableDialogWindow(activity, activity.window, title, "",
            activity.getString(android.R.string.cancel), activity.getString(android.R.string.ok), light,
            edge = NativeSheetEdge.fromTrigger(anchor),
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = slots,
        ) { decision ->
            if (!closed && decision == SheetDecision.PRIMARY && preference.isEnabled) {
                val next = pending.toSet()
                if (multiChanged && preference.callChangeListener(next)) preference.values = next
            }
        }
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        window.dialog.setOnDismissListener { dispose() }
        lifecycle.addObserver(observer)
        window.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        refresh()
    }

    fun show() = window.dialog.show()

    fun refresh() {
        if (closed) return
        val dark = activity.nativeThemeIsDark()
        group.background = settingsGroupBackground(activity, light)
        toggles.forEach { (id, row) -> row.bindToggle(id in pending, preference.isEnabled, dark) }
        if (::window.isInitialized) window.setPrimaryEnabled(preference.isEnabled)
    }

    override fun close() {
        if (closed) return
        window.dialog.dismiss()
        dispose()
    }

    private fun dispose() {
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        toggles.forEach { it.second.close() }
        window.close()
        onClosed()
    }
}
