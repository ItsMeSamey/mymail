package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.DialogInterface
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import androidx.activity.ComponentActivity
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.notification.VibratePattern
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsIntegerSlider
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground

/** The preference fragment owns confirmation. Moving the slider only changes this window's draft. */
internal class VibrationNativeSheet(
    private val activity: ComponentActivity,
    title: String,
    initialEnabled: Boolean,
    entries: List<String>,
    private val entryValues: List<Int>,
    initialPattern: VibratePattern,
    initialTimes: Int,
    private val onPreview: (VibratePattern, Int) -> Unit,
    onAction: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) : AutoCloseable {
    var isVibrationEnabled = initialEnabled
        private set
    private var checkedEntryIndex = entryValues.indexOf(initialPattern.serialize()).coerceAtLeast(0)
    val vibratePattern get() = VibratePattern.deserialize(entryValues[checkedEntryIndex])
    var vibrationTimes = initialTimes.coerceIn(1, 10)
        private set

    private val light = AppCompatR.attr.isLightTheme
    private val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
    private var disposed = false
    private var tracking = false
    private val slider = SettingsIntegerSlider(activity, light)
    private val repeat = SettingsActionRow(activity, light)
    private val rows = mutableListOf<SettingsActionRow>()
    private lateinit var owner: PortableDialogWindow
    val dialog: Dialog get() = owner.dialog
    private val observer = LifecycleEventObserver { _, event ->
        owner.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }
    private val toggle = SettingsToggleRow(activity,
        NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply {
            setLabel(activity.getString(R.string.account_settings_vibrate_enable))
        }, null, SettingsSwitchMark(activity, initialEnabled, darkTheme = activity.nativeThemeIsDark()),
    ) { enabled ->
        if (admits()) {
            isVibrationEnabled = enabled
            bindAppearance()
        }
    }

    init {
        require(entries.size == entryValues.size && entries.isNotEmpty())
        toggle.filterTouchesWhenObscured = true
        group.addView(toggle)
        val heading = NativeSettingsLabel(activity, NativeSettingsLabel.Role.SECTION_TITLE, light).apply {
            setLabel(activity.getString(R.string.account_settings_vibrate_pattern_label))
            isAccessibilityHeading = true
        }
        val inset = (16 * activity.resources.displayMetrics.density).toInt()
        heading.setPaddingRelative(inset, inset, inset, inset / 2)
        group.addView(heading)
        entries.forEachIndexed { index, name ->
            val row = SettingsActionRow(activity, light).apply {
                bind(name, null, null) {
                    if (admits() && isVibrationEnabled) {
                        checkedEntryIndex = index
                        bindAppearance()
                        onPreview(vibratePattern, vibrationTimes)
                    }
                }
                setEdges(index == 0, index == entries.lastIndex)
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = RadioButton::class.java.name
                        info.isCheckable = true
                        info.isChecked = index == checkedEntryIndex
                    }
                }
            }
            rows += row
            group.addView(row)
        }
        group.addView(repeat)
        slider.id = R.id.vibrationTimesSeekBar
        repeat.titleView.labelFor = slider.id
        slider.min = 1
        slider.max = 10
        slider.progress = vibrationTimes
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!disposed) {
                    vibrationTimes = progress
                    bindRepeat()
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) { tracking = true }
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        slider.onInteractionFinished = { cancelled ->
            val completed = tracking
            tracking = false
            if (completed && !cancelled && admits() && isVibrationEnabled) onPreview(vibratePattern, vibrationTimes)
        }
        group.addView(slider, LinearLayout.LayoutParams(-1, -2).apply { marginStart = inset; marginEnd = inset })
        owner = PortableDialogWindow(activity, activity.window, title, "", activity.getString(R.string.cancel_action),
            activity.getString(R.string.okay_action), light,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots.withWindowActions(group, ::bindAppearance),
        ) { decision ->
            if (!disposed) {
                if (decision == SheetDecision.PRIMARY) onAction(DialogInterface.BUTTON_POSITIVE) else onDismissRequest()
            }
        }
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        activity.lifecycle.addObserver(observer)
        owner.setOwnerResumed(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    private fun admits() = !disposed && ::owner.isInitialized && owner.acceptsContentAction()

    private fun bindRepeat() = repeat.bind(activity.getString(R.string.account_settings_vibrate_times), vibrationTimes.toString(), null)

    private fun bindAppearance() {
        if (disposed) return
        group.background = settingsGroupBackground(activity, light)
        toggle.bindToggle(isVibrationEnabled, true, activity.nativeThemeIsDark())
        rows.forEachIndexed { index, row ->
            row.isEnabled = isVibrationEnabled
            row.isSelected = checkedEntryIndex == index
        }
        bindRepeat()
        slider.isEnabled = isVibrationEnabled
        slider.bindAppearance()
    }

    override fun close() {
        if (disposed) return
        disposed = true
        activity.lifecycle.removeObserver(observer)
        slider.close()
        toggle.close()
        owner.close()
    }
}
