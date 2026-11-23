package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.takisoft.datetimepicker.widget.TimePicker
import androidx.preference.DialogPreference
import com.takisoft.preferencex.TimePickerPreference
import com.takisoft.preferencex.ColorPickerPreference
import com.takisoft.colorpicker.ColorPickerPaletteFlex
import com.takisoft.colorpicker.ColorPickerDialog
import java.util.Calendar
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.view.NativeActionDescriptionView

/** A retained native choice sheet; only multi-choice edits wait for explicit confirmation. */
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
    private val initial = anchor.context.reverbUiEnvironment()
    private val values: List<String> = when (preference) {
        is ListPreference -> preference.entryValues.map(CharSequence::toString)
        is MultiSelectListPreference -> preference.entryValues.map(CharSequence::toString)
        is TimePickerPreference, is ColorPickerPreference -> emptyList()
        else -> error("Unsupported preference sheet")
    }
    private val labels: List<String> = when (preference) {
        is ListPreference -> preference.entries.map(CharSequence::toString)
        is MultiSelectListPreference -> preference.entries.map(CharSequence::toString)
        else -> emptyList()
    }
    private val pending = when (preference) {
        is ListPreference -> setOfNotNull(preference.value)
        is MultiSelectListPreference -> restoredDraft ?: preference.values
        is TimePickerPreference -> restoredDraft ?: preference.initialReverbChoiceValues()
        is ColorPickerPreference -> setOf(preference.color.toString())
        else -> emptySet()
    }.filterTo(linkedSetOf()) { preference is TimePickerPreference || preference is ColorPickerPreference || it in values }
    private var closed = false
    private var multiChanged = restoredMultiChanged
    private var timePicker: TimePicker? = null
    private var colorPalette: ColorPickerPaletteFlex? = null
    private val closeGlyph = object : NativeActionDescriptionView(
        anchor.context, anchor.context.getString(android.R.string.cancel),
    ) {
        private val glyph = context.getDrawable(android.R.drawable.ic_menu_close_clear_cancel)!!.mutate()
        override fun onDraw(canvas: android.graphics.Canvas) {
            glyph.setBounds(0, 0, width, height)
            glyph.draw(canvas)
        }
        fun tint(color: Int) { glyph.setTint(color); invalidate() }
    }
    private val sheet = NativeActionSheet(
        anchor,
        initial.appearance.modals.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        preference.dialogTitleText(),
        onDismiss = { close() },
        closeIcon = NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeGlyph.bindAccessibility(cursor) { node(closeGlyph) } },
            closeGlyph::tint,
        ),
    )
    private val body = InteropFrame(sheet.context) { bindAppearance() }
    private val actions = InteropFrame(sheet.context) { bindAppearance() }
    private val group = initial.appearance.groupSurfaces.settingsGroup.create(sheet.context)
    private val actionColumn = LinearLayout(sheet.context).apply { orientation = LinearLayout.HORIZONTAL }
    private val singleRows = mutableListOf<Pair<String, NativeSettingsRow>>()
    private val toggleRows = mutableListOf<Pair<String, NativeToggleRow>>()
    private val buttons = mutableListOf<NativeMaterialButtonView>()
    private val primaryButtons = mutableSetOf<NativeMaterialButtonView>()
    private val toggleLabels = mutableListOf<NativeText>()
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionsInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)

    init {
        require(labels.size == values.size)
        body.addView(group, FrameLayout.LayoutParams(-1, -2))
        actions.addView(actionColumn, FrameLayout.LayoutParams(-1, -2))
        if (preference is TimePickerPreference) {
            createTimePicker(preference)
        } else if (preference is ColorPickerPreference) {
            createColorPicker(preference)
        }
        values.forEachIndexed { index, id ->
            val row: View = if (preference is MultiSelectListPreference) {
                NativeToggleRow(
                    sheet.context,
                    NativeText(sheet.context, initial.colors.settingsControls).apply { text = labels[index] }.also { toggleLabels += it },
                    null,
                    NativeMaterialSwitchView(sheet.context, initial.colors.switchPalette),
                    onChanged = { checked ->
                        if (!closed && preference.isEnabled) {
                            val changed = if (checked) pending.add(id) else pending.remove(id)
                            if (changed) {
                                multiChanged = true
                                onMultiChanged()
                            }
                            onDraftChanged(pending.toSet())
                            bindAppearance()
                        }
                    },
                ).also { toggleRows += id to it }
            } else {
                NativeSettingsRow(sheet.context, initial.colors.settingsControls).apply {
                    bind(labels[index]) {
                        if (!closed && preference.isEnabled) {
                            if (preference.callChangeListener(id)) (preference as ListPreference).value = id
                            close()
                        }
                    }
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = android.widget.RadioButton::class.java.name
                            info.isCheckable = true
                            info.isChecked = id in pending
                        }
                    }
                }.also { singleRows += id to it }
            }
            row.filterTouchesWhenObscured = true
            group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
        }
        addButton(sheet.context.getString(android.R.string.cancel), primary = false) { close() }
        if (preference is TimePickerPreference) {
            addButton(sheet.context.getString(android.R.string.ok), primary = true) {
                val picker = requireNotNull(timePicker)
                if (!picker.validateInput()) return@addButton
                picker.clearFocus()
                val time = TimePickerPreference.TimeWrapper(picker.hour, picker.minute)
                if (preference.isEnabled) {
                    if (preference.callChangeListener(time)) preference.setTime(time.hour, time.minute)
                    close()
                }
            }
        }
        if (preference is MultiSelectListPreference) {
            addButton(sheet.context.getString(android.R.string.ok), primary = true) {
                val next = pending.toSet()
                if (preference.isEnabled) {
                    if (multiChanged && preference.callChangeListener(next)) preference.values = next
                    close()
                }
            }
        }
        sheet.setOnDismissListener { dispose() }
        sheet.setContent(
            body, actions,
            listOf(
                sheet.contentContext.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
                sheet.contentContext.hit(actions, listOf(actionsInput), minimumTouchTarget = Size.Zero),
            ),
            scrollable = preference !is ColorPickerPreference,
        )
        bindAppearance()
    }

    fun show() = sheet.show()

    fun refresh() = bindAppearance()

    /** Transient widget state only; never writes a preference or applies a pending edit. */
    fun savePickerState(): android.util.SparseArray<android.os.Parcelable>? = timePicker?.let { picker ->
        android.util.SparseArray<android.os.Parcelable>().also(picker::saveHierarchyState)
    }

    private fun createTimePicker(preference: TimePickerPreference) {
        val source = pending.firstOrNull()?.split(":")?.mapNotNull(String::toIntOrNull)
        val fallback = preference.initialReverbChoiceValues().single().split(":").map(String::toInt)
        val hour = source?.getOrNull(0)?.takeIf { it in 0..23 } ?: fallback[0]
        val minute = source?.getOrNull(1)?.takeIf { it in 0..59 } ?: fallback[1]
        val pickerContext = android.view.ContextThemeWrapper(
            sheet.context, com.takisoft.datetimepicker.R.style.ThemeOverlay_Material_Dialog_TimePicker,
        )
        val content = android.view.LayoutInflater.from(pickerContext).inflate(
            com.takisoft.datetimepicker.R.layout.time_picker_dialog, group, false,
        )
        val picker = content.findViewById<TimePicker>(com.takisoft.datetimepicker.R.id.timePicker).apply {
            setIs24HourView(when (preference.hourFormat) {
                TimePickerPreference.FORMAT_24H -> true
                TimePickerPreference.FORMAT_12H -> false
                else -> android.text.format.DateFormat.is24HourFormat(context)
            })
            this.hour = hour
            this.minute = minute
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            filterTouchesWhenObscured = true
            setOnTimeChangedListener { _, h, m ->
                pending.clear()
                pending.add("$h:$m")
                onDraftChanged(pending.toSet())
            }
        }
        timePicker = picker
        restoredPickerState?.let(picker::restoreHierarchyState)
        group.addRow(content, NativeGroupLayout.LayoutParams(-1, -2))
    }

    private fun createColorPicker(preference: ColorPickerPreference) {
        val params = ColorPickerDialog.Params.Builder(sheet.context)
            .setSelectedColor(preference.color)
            .setColors(preference.colors)
            .setColorContentDescriptions(preference.colorDescriptions)
            .setSize(preference.size)
            .setSortColors(preference.isSortColors)
            .setColumns(preference.columns)
            .build()
        val palette = ColorPickerPaletteFlex(sheet.context).apply {
            filterTouchesWhenObscured = true
            setOnColorSelectedListener { color ->
                if (!closed && preference.isEnabled) {
                    if (preference.callChangeListener(color)) preference.color = color
                    close()
                }
            }
            setup(params)
        }
        colorPalette = palette
        group.addRow(palette, NativeGroupLayout.LayoutParams(-1, -2))
    }

    private fun addButton(label: String, primary: Boolean, action: () -> Unit) {
        val recipe = if (primary) initial.appearance.buttons.filled else initial.appearance.buttons.neutralText
        val button = NativeMaterialButtonView(
            sheet.context, recipe, initial.textDensity, initial.fontResolver, onClick = action,
        ).apply { filterTouchesWhenObscured = true; bind(label, true, initial.colors.buttonPalette) }
        buttons += button
        if (primary) primaryButtons += button
        actionColumn.addView(NativeButtonTouchTarget(button), LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun bindAppearance() {
        if (closed) return
        if (preference is ListPreference) {
            pending.clear()
            preference.value?.takeIf { it in values }?.let(pending::add)
        }
        val ui = sheet.context.reverbUiEnvironment()
        sheet.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        singleRows.forEach { (id, row) ->
            row.applyPalette(ui.colors.settingsControls)
            row.isSelected = id in pending
            row.isEnabled = preference.isEnabled
        }
        timePicker?.isEnabled = preference.isEnabled
        colorPalette?.isEnabled = preference.isEnabled
        toggleLabels.forEach { it.setTextColor(ui.colors.ink) }
        toggleRows.forEach { (id, row) ->
            row.bindToggle(id in pending, preference.isEnabled, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        }
        buttons.forEach {
            it.bindTypography(ui.textDensity, ui.fontResolver)
            it.bind(it.label.getText(), it !in primaryButtons || preference.isEnabled, ui.colors.buttonPalette)
        }
    }

    override fun close() {
        if (closed) return
        sheet.dismiss()
        dispose()
    }

    private fun dispose() {
        if (closed) return
        closed = true
        bodyInput.close()
        actionsInput.close()
        toggleRows.forEach { it.second.close() }
        buttons.forEach(NativeMaterialButtonView::close)
        onClosed()
    }

    private class InteropFrame(context: Context, private val changed: () -> Unit) :
        FrameLayout(context), NativeAndroidInteropHost {
        override val nativeInteropRequests = NativeAndroidInteropRequests()
        init { filterTouchesWhenObscured = true }
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            nativeInteropRequests.request(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            changed()
        }
    }
}

private fun Preference.dialogTitleText(): String =
    (this as? DialogPreference)?.dialogTitle?.toString() ?: title.toString()

internal fun Preference.supportsReverbChoiceSheet(): Boolean =
    this is ListPreference || this is MultiSelectListPreference || this is TimePickerPreference || this is ColorPickerPreference

internal fun Preference.initialReverbChoiceValues(): Set<String> = when (this) {
    is ListPreference -> setOfNotNull(value)
    is MultiSelectListPreference -> values.toSet()
    is ColorPickerPreference -> setOf(color.toString())
    is TimePickerPreference -> {
        val calendar = Calendar.getInstance()
        (time ?: pickerTime)?.let { calendar.time = it }
        setOf("${calendar.get(Calendar.HOUR_OF_DAY)}:${calendar.get(Calendar.MINUTE)}")
    }
    else -> emptySet()
}
