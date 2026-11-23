package app.smallthings.email.core.ui.setting.dialog

import android.content.Context
import android.widget.FrameLayout
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.controls.ControlPalette

/** Retains the library's native selector; stable IDs remain owned by the setting model. */
internal class NativeSettingSegments<T>(
    context: Context,
    private var options: List<SettingValue.SegmentedButton.SegmentedButtonOption<T>>,
    initialId: String,
    @Suppress("UNUSED_PARAMETER") palette: ControlPalette,
    private var onSelect: (SettingValue.SegmentedButton.SegmentedButtonOption<T>) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private var selectedId = initialId
    private var environment = context.reverbUiEnvironment()
    private val selector = environment.appearance.settingsSelectors.createSegmentedControl(
        context, environment.colors.settingsControls, environment.textDensity.density,
    )

    private val touchTarget = ReverbSegmentedTouchTarget(context, selector)

    init {
        addView(touchTarget, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        selector.onSelectionRequest = { id ->
            val option = options.find { it.id == id }
            if (option == null) false else {
                onSelect(option)
                true
            }
        }
        bindOptions(options, initialId, onSelect)
    }

    fun bindOptions(
        options: List<SettingValue.SegmentedButton.SegmentedButtonOption<T>>,
        selectedId: String,
        onSelect: (SettingValue.SegmentedButton.SegmentedButtonOption<T>) -> Unit,
    ) {
        this.options = options
        this.selectedId = selectedId
        this.onSelect = onSelect
        environment = context.reverbUiEnvironment()
        selector.bind(options.map { NativeChoice(it.id, it.title()) }, selectedId,
            environment.colors.settingsControls, environment.textDensity.density)
    }

    override fun close() = touchTarget.close()
}
