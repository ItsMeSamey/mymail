package app.smallthings.email.legacy.ui.settings.general

import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.DialogPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import app.smallthings.email.android.R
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

/** A retained editor for compound choices and time values with explicit confirmation. */
internal class ReverbPreferenceSheet(
    anchor: View,
    private val preference: Preference,
    restoredDraft: Set<String>?,
    restoredMultiChanged: Boolean,
    private val onMultiChanged: () -> Unit,
    private val restoredPickerState: android.util.SparseArray<android.os.Parcelable>?,
    private val onDraftChanged: (Set<String>) -> Unit,
    private val onClosed: () -> Unit,
) : AutoCloseable {
    private val activity = requireNotNull(anchor.context.findActivity())
    private val lifecycle = (activity as LifecycleOwner).lifecycle
    private val light = AppCompatR.attr.isLightTheme
    private val values: List<String> = when (preference) {
        is MultiSelectListPreference -> preference.entryValues.map(CharSequence::toString)
        is ReverbTimePreference -> emptyList()
        else -> error("Unsupported preference sheet")
    }
    private val labels: List<String> = when (preference) {
        is MultiSelectListPreference -> preference.entries.map(CharSequence::toString)
        else -> emptyList()
    }
    private val pending = when (preference) {
        is MultiSelectListPreference -> restoredDraft ?: preference.values
        is ReverbTimePreference -> restoredDraft ?: preference.initialReverbChoiceValues()
        else -> emptySet()
    }.filterTo(linkedSetOf()) { preference is ReverbTimePreference || it in values }
    private var closed = false
    private var multiChanged = restoredMultiChanged
    private var timePicker: NativeSettingsTimeEditor? = null
    private val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
    private val toggles = mutableListOf<Pair<String, SettingsToggleRow>>()
    private lateinit var window: PortableDialogWindow
    private val observer = LifecycleEventObserver { _, event ->
        window.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }

    init {
        require(labels.size == values.size)
        if (preference is ReverbTimePreference) {
            val value = ReverbTimeValue.parse(pending.firstOrNull()) ?: preference.initialTime()
            val state = restoredPickerState?.get(R.id.settings_time_editor_state) as? android.os.Bundle
            timePicker = NativeSettingsTimeEditor(activity, value, preference.use24HourClock, state) { next ->
                pending.clear()
                pending.add(next.encode())
                onDraftChanged(pending.toSet())
            }
        }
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
        val slots = SheetContentSlots.withWindowActions(timePicker ?: group, ::refresh) {
            preference.isEnabled && (timePicker == null || timePicker?.validate() != null)
        }
        window = PortableDialogWindow(activity, activity.window, preference.dialogTitleText(), "",
            activity.getString(android.R.string.cancel), activity.getString(android.R.string.ok), light,
            edge = NativeSheetEdge.fromTrigger(anchor),
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = slots,
        ) { decision ->
            if (!closed && decision == SheetDecision.PRIMARY && preference.isEnabled) {
                when (preference) {
                    is ReverbTimePreference -> timePicker?.validate()?.let { if (preference.callChangeListener(it)) preference.setTime(it) }
                    is MultiSelectListPreference -> {
                        val next = pending.toSet()
                        if (multiChanged && preference.callChangeListener(next)) preference.values = next
                    }
                }
            }
        }
        if (timePicker != null) window.useEditorBackPriority()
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
        timePicker?.apply { bindEnabled(preference.isEnabled); bindAppearance() }
        toggles.forEach { (id, row) -> row.bindToggle(id in pending, preference.isEnabled, dark) }
        if (::window.isInitialized) window.setPrimaryEnabled(preference.isEnabled)
    }

    /** Raw native editor drafts, selection, errors and period stay transient. */
    fun savePickerState(): android.util.SparseArray<android.os.Parcelable>? = timePicker?.let { picker ->
        android.util.SparseArray<android.os.Parcelable>().apply {
            put(R.id.settings_time_editor_state, picker.saveState())
        }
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
        timePicker?.close()
        toggles.forEach { it.second.close() }
        window.close()
        onClosed()
    }
}

private fun Preference.dialogTitleText(): String =
    (this as? DialogPreference)?.dialogTitle?.toString() ?: title.toString()

internal fun Preference.supportsReverbChoiceSheet(): Boolean =
    this is MultiSelectListPreference || this is ReverbTimePreference

internal fun Preference.initialReverbChoiceValues(): Set<String> = when (this) {
    is MultiSelectListPreference -> values.toSet()
    is ReverbTimePreference -> setOf(initialTime().encode())
    else -> emptySet()
}
