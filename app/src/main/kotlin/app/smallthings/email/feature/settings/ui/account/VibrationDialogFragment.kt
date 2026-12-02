package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.preference.PreferenceDialogFragmentCompat
import app.smallthings.email.legacy.ui.base.bundle.getEnum
import app.smallthings.email.legacy.ui.base.bundle.putEnum
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import org.koin.android.ext.android.inject

class VibrationDialogFragment : PreferenceDialogFragmentCompat() {
    private val vibrator: Vibrator by inject()

    private val vibrationPreference: VibrationPreference
        get() = preference as VibrationPreference

    private lateinit var renderer: VibrationNativeSheet

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val isVibrationEnabled: Boolean
        val vibratePattern: VibratePattern
        val vibrationTimes: Int
        if (savedInstanceState != null) {
            isVibrationEnabled = savedInstanceState.getBoolean(STATE_VIBRATE)
            vibratePattern = savedInstanceState.getEnum(STATE_VIBRATE_PATTERN)
            vibrationTimes = savedInstanceState.getInt(STATE_VIBRATION_TIMES)
        } else {
            isVibrationEnabled = vibrationPreference.isVibrationEnabled
            vibratePattern = vibrationPreference.vibratePattern
            vibrationTimes = vibrationPreference.vibrationTimes
        }

        renderer = VibrationNativeSheet(
            anchor = requireActivity().window.decorView,
            title = (vibrationPreference.dialogTitle ?: vibrationPreference.title).toString(),
            initialEnabled = isVibrationEnabled,
            entries = vibrationPreference.entries.map { it.toString() },
            entryValues = vibrationPreference.entryValues.map { it.toString().toInt() },
            initialPattern = vibratePattern,
            initialTimes = vibrationTimes,
            onPreview = { pattern, times ->
                vibrator.vibrate(NotificationVibration.getSystemPattern(pattern, times))
            },
            onAction = { which ->
                renderer.close()
                onClick(renderer.dialog, which)
                dismiss()
            },
            onDismissRequest = {
                renderer.close()
                dismiss()
            },
        )
        // PreferenceDialogFragment owns the result; close/Back/scrim default to Cancel.
        onClick(renderer.dialog, DialogInterface.BUTTON_NEGATIVE)
        return renderer.dialog
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        if (positiveResult) {
            vibrationPreference.setVibration(
                isVibrationEnabled = renderer.isVibrationEnabled,
                vibratePattern = renderer.vibratePattern,
                vibrationTimes = renderer.vibrationTimes,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_VIBRATE, renderer.isVibrationEnabled)
        outState.putEnum(STATE_VIBRATE_PATTERN, renderer.vibratePattern)
        outState.putInt(STATE_VIBRATION_TIMES, renderer.vibrationTimes)
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (::renderer.isInitialized) renderer.close()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        if (::renderer.isInitialized) renderer.close()
        super.onDestroyView()
    }

    companion object {
        private const val STATE_VIBRATE = "vibrate"
        private const val STATE_VIBRATE_PATTERN = "vibratePattern"
        private const val STATE_VIBRATION_TIMES = "vibrationTimes"
    }
}
