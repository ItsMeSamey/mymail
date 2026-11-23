package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeSliderKeyboardPolicy
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.view.NativeActionDescriptionView
import app.smallthings.email.legacy.ui.base.R as BaseR

/** Owns only an uncommitted dialog draft; the preference fragment owns confirmation/persistence. */
internal class VibrationNativeSheet(
    anchor: View,
    title: String,
    initialEnabled: Boolean,
    entries: List<String>,
    private val entryValues: List<Int>,
    initialPattern: VibratePattern,
    initialTimes: Int,
    private val onPreview: (VibratePattern, Int) -> Unit,
    private val onAction: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) : AutoCloseable {
    var isVibrationEnabled = initialEnabled
        private set
    private var checkedEntryIndex = entryValues.indexOf(initialPattern.serialize()).takeIf { it != -1 } ?: 0
    val vibratePattern: VibratePattern
        get() = VibratePattern.deserialize(entryValues[checkedEntryIndex])
    var vibrationTimes = initialTimes
        private set
    private var disposed = false
    private var sliderTouchActive = false
    private val initial = anchor.context.reverbUiEnvironment()
    private val closeGlyph = object : NativeActionDescriptionView(
        anchor.context, anchor.context.getString(BaseR.string.cancel_action),
    ) {
        private val glyph = context.getDrawable(android.R.drawable.ic_menu_close_clear_cancel)!!.mutate()
        override fun onDraw(canvas: android.graphics.Canvas) {
            glyph.setBounds(0, 0, width, height)
            glyph.draw(canvas)
        }
        fun tint(color: Int) { glyph.setTint(color); invalidate() }
    }
    val dialog = NativeActionSheet(
        anchor,
        initial.appearance.modals.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        title,
        onDismiss = onDismissRequest,
        closeIcon = NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeGlyph.bindAccessibility(cursor) { node(closeGlyph) } },
            closeGlyph::tint,
        ),
    )
    private val body = InteropFrame(dialog.context) { bindAppearance() }
    private val actions = InteropFrame(dialog.context) { bindAppearance() }
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionsInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
    private val group = initial.appearance.groupSurfaces.settingsGroup.create(dialog.context)
    private val buttonRow = LinearLayout(dialog.context).apply { orientation = LinearLayout.HORIZONTAL }
    private val toggleLabel = ParagraphView(
        dialog.context, initial.appearance.typography[NativeTypographyRole.BODY_LARGE],
        initial.textDensity, initial.fontResolver, initial.colors.ink,
    ).apply { setText(context.getString(R.string.account_settings_vibrate_enable)) }
    private val toggle = NativeToggleRow(
        dialog.context, toggleLabel, null,
        NativeMaterialSwitchView(dialog.context, initial.colors.switchPalette),
        onChanged = { enabled ->
            if (!disposed) {
                isVibrationEnabled = enabled
                bindAppearance()
            }
        },
    )
    private val patternHeading = smallthingz.ui.text.view.ParagraphView(
        dialog.context, initial.appearance.settingsSelectors.sectionTitle,
        initial.textDensity, initial.fontResolver, initial.colors.ink,
    ).apply {
        setText(context.getString(R.string.account_settings_vibrate_pattern_label))
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }
    private val patternRows = mutableListOf<NativeSettingsRow>()
    private val repeatRow = NativeSettingsRow(dialog.context, initial.colors.settingsControls)
    private val slider = NativeSlider(dialog.context, initial.colors.settingsControls)
    private val buttons = mutableListOf<NativeMaterialButtonView>()

    init {
        require(entries.size == entryValues.size && entries.isNotEmpty())
        body.addView(group, FrameLayout.LayoutParams(-1, -2))
        actions.addView(buttonRow, FrameLayout.LayoutParams(-1, -2))
        toggle.filterTouchesWhenObscured = true
        group.addRow(toggle, NativeGroupLayout.LayoutParams(-1, -2))
        group.addRow(patternHeading, NativeGroupLayout.LayoutParams(-1, -2))
        entries.forEachIndexed { index, label ->
            val row = NativeSettingsRow(dialog.context, initial.colors.settingsControls).apply {
                bind(label) {
                    if (!disposed && isVibrationEnabled) {
                        checkedEntryIndex = index
                        preview()
                        bindAppearance()
                    }
                }
                filterTouchesWhenObscured = true
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = android.widget.RadioButton::class.java.name
                        info.isCheckable = true
                        info.isChecked = index == checkedEntryIndex
                    }
                }
            }
            patternRows += row
            group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        }
        repeatRow.bind(
            title = dialog.context.getString(R.string.account_settings_vibrate_times),
            value = vibrationTimes.toString(),
        )
        repeatRow.isFocusable = false
        repeatRow.isClickable = false
        slider.id = R.id.vibrationTimesSeekBar
        repeatRow.titleView.labelFor = slider.id
        slider.filterTouchesWhenObscured = true
        slider.setKeyboardPolicy(NativeSliderKeyboardPolicy.NATIVE_INTEGER)
        slider.min = 1
        slider.max = 10
        slider.setProgress(vibrationTimes, false)
        // Draft changes remain immediate. Preview only an uncancelled touch completion.
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (disposed) return
                vibrationTimes = progress
                repeatRow.valueView.text = vibrationTimes.toString()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) { sliderTouchActive = true }
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        slider.onInteractionFinished = { _, cancelled ->
            val completedTouch = sliderTouchActive
            sliderTouchActive = false
            if (completedTouch && !cancelled) preview()
        }
        group.addRow(repeatRow, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        group.addRow(slider, NativeGroupLayout.LayoutParams(-1, -2))
        addButton(BaseR.string.cancel_action, primary = false, action = DialogInterface.BUTTON_NEGATIVE)
        addButton(BaseR.string.okay_action, primary = true, action = DialogInterface.BUTTON_POSITIVE)
        dialog.setContent(
            body, actions,
            listOf(
                dialog.contentContext.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
                dialog.contentContext.hit(actions, listOf(actionsInput), minimumTouchTarget = Size.Zero),
            ),
            scrollable = true,
        )
        bindAppearance()
    }

    private fun preview() {
        if (!disposed && isVibrationEnabled) onPreview(vibratePattern, vibrationTimes)
    }

    private fun addButton(label: Int, primary: Boolean, action: Int) {
        val style = if (primary) initial.appearance.buttons.filled else initial.appearance.buttons.neutralText
        val button = NativeMaterialButtonView(
            dialog.context, style, initial.textDensity, initial.fontResolver,
            onClick = { if (!disposed) onAction(action) },
        ).apply {
            filterTouchesWhenObscured = true
            bind(context.getString(label), true, initial.colors.buttonPalette)
        }
        buttons += button
        buttonRow.addView(NativeButtonTouchTarget(button), LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun bindAppearance() {
        if (disposed) return
        val ui = dialog.context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        patternHeading.setTypography(ui.appearance.settingsSelectors.sectionTitle, ui.textDensity, ui.fontResolver)
        patternHeading.animateTextColor(ui.colors.ink)
        val headingLayout = ui.appearance.settingsSelectors
        val side = (headingLayout.recordingSection.sideInsetDp * ui.textDensity.density).toInt()
        patternHeading.setPaddingRelative(
            side, (headingLayout.recordingSection.titleTopInsetDp * ui.textDensity.density).toInt(),
            side, (headingLayout.retentionSection.stackedGapDp * ui.textDensity.density).toInt(),
        )
        val sliderLayout = slider.layoutParams as NativeGroupLayout.LayoutParams
        sliderLayout.marginStart = side
        sliderLayout.marginEnd = side
        slider.layoutParams = sliderLayout
        toggleLabel.setTypography(
            ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver,
        )
        toggleLabel.animateTextColor(ui.colors.ink)
        toggle.bindToggle(isVibrationEnabled, true, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        patternRows.forEachIndexed { index, row ->
            row.applyPalette(ui.colors.settingsControls)
            row.isSelected = index == checkedEntryIndex
            row.isEnabled = isVibrationEnabled
        }
        repeatRow.applyPalette(ui.colors.settingsControls)
        repeatRow.valueView.text = vibrationTimes.toString()
        slider.applyPalette(ui.colors.settingsControls)
        slider.isEnabled = isVibrationEnabled
        buttons.forEach {
            it.bindTypography(ui.textDensity, ui.fontResolver)
            it.bind(it.label.getText(), true, ui.colors.buttonPalette)
        }
    }

    override fun close() {
        if (disposed) return
        disposed = true
        sliderTouchActive = false
        slider.onInteractionFinished = null
        slider.setOnSeekBarChangeListener(null)
        slider.cancelUserInteraction()
        toggle.close()
        buttons.forEach(NativeMaterialButtonView::close)
        bodyInput.close()
        actionsInput.close()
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
