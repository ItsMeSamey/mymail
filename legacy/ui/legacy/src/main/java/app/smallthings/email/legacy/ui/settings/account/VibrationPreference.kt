package app.smallthings.email.legacy.ui.settings.account

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.settings.general.bindNative
import androidx.core.content.res.TypedArrayUtils
import androidx.preference.ListPreference
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.feature.notification.VibratePattern

/**
 * Preference to configure the vibration pattern used for a notification (enable/disable, pattern, repeat count).
 */
@SuppressLint("RestrictedApi")
class VibrationPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = TypedArrayUtils.getAttr(
        context,
        androidx.preference.R.attr.preferenceStyle,
        android.R.attr.preferenceStyle,
    ),
    defStyleRes: Int = 0,
) : ListPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }

    internal var isVibrationEnabled: Boolean = false
        private set

    internal var vibratePattern = DEFAULT_VIBRATE_PATTERN
        private set

    internal var vibrationTimes: Int = DEFAULT_VIBRATION_TIMES
        private set

    override fun onSetInitialValue(defaultValue: Any?) {
        val encoded = getPersistedString(defaultValue as String?)
        val (isVibrationEnabled, vibrationPattern, vibrationTimes) = decode(encoded)

        this.isVibrationEnabled = isVibrationEnabled
        this.vibratePattern = vibrationPattern
        this.vibrationTimes = vibrationTimes

        updateSummary()
    }

    override fun onClick() {
        preferenceManager.showDialog(this)
    }

    fun setVibration(isVibrationEnabled: Boolean, vibratePattern: VibratePattern, vibrationTimes: Int) {
        bindVibration(isVibrationEnabled, vibratePattern, vibrationTimes)
        persistString(encode(isVibrationEnabled, vibratePattern, vibrationTimes))
    }

    fun bindVibration(isVibrationEnabled: Boolean, vibratePattern: VibratePattern, vibrationTimes: Int) {
        this.isVibrationEnabled = isVibrationEnabled
        this.vibratePattern = vibratePattern
        this.vibrationTimes = vibrationTimes
        updateSummary()
    }

    private fun updateSummary() {
        summary = if (isVibrationEnabled) {
            val index = entryValues.indexOf(vibratePattern.serialize().toString())
            entries[index]
        } else {
            context.getString(R.string.account_settings_vibrate_summary_disabled)
        }
    }

    companion object {
        private val DEFAULT_VIBRATE_PATTERN = VibratePattern.Default
        private const val DEFAULT_VIBRATION_TIMES = 1


        fun encode(isVibrationEnabled: Boolean, vibratePattern: VibratePattern, vibrationTimes: Int): String {
            return "$isVibrationEnabled|${vibratePattern.name}|$vibrationTimes"
        }

        fun decode(encoded: String): Triple<Boolean, VibratePattern, Int> {
            val parts = encoded.split('|')
            val isVibrationEnabled = parts[0].toBoolean()
            val vibrationPattern = VibratePattern.valueOf(parts[1])
            val vibrationTimes = parts[2].toInt()
            return Triple(isVibrationEnabled, vibrationPattern, vibrationTimes)
        }
    }
}
