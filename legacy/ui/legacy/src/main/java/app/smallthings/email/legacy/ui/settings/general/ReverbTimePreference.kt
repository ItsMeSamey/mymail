package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.TypedArray
import android.text.format.DateFormat
import android.util.AttributeSet
import androidx.preference.DialogPreference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R
import java.util.Calendar
import java.util.Locale

/** Stable wall-clock value. Settings backups continue to store ASCII HH:mm. */
data class ReverbTimeValue(val hour: Int, val minute: Int) {
    init { require(hour in 0..23 && minute in 0..59) }
    fun encode(): String = String.format(Locale.US, "%02d:%02d", hour, minute)

    companion object {
        fun parse(value: String?): ReverbTimeValue? {
            val parts = value?.split(':') ?: return null
            if (parts.size != 2) return null
            val hour = parts[0].toIntOrNull() ?: return null
            val minute = parts[1].toIntOrNull() ?: return null
            return if (hour in 0..23 && minute in 0..59) ReverbTimeValue(hour, minute) else null
        }

        fun fromDisplay(hour: String, minute: String, use24Hour: Boolean, afternoon: Boolean): ReverbTimeValue? {
            val displayedHour = localizedInt(hour) ?: return null
            val displayedMinute = localizedInt(minute) ?: return null
            val range = if (use24Hour) 0..23 else 1..12
            if (displayedHour !in range || displayedMinute !in 0..59) return null
            val actualHour = if (use24Hour) displayedHour else displayedHour % 12 + if (afternoon) 12 else 0
            return ReverbTimeValue(actualHour, displayedMinute)
        }

        internal fun localizedInt(text: String): Int? {
            if (text.isEmpty() || text.length > 2) return null
            var value = 0
            for (character in text) {
                val digit = Character.digit(character, 10)
                if (digit < 0) return null
                value = value * 10 + digit
            }
            return value
        }
    }
}

class ReverbTimePreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : DialogPreference(context, attrs, defStyleAttr, defStyleRes) {
    var time: ReverbTimeValue? = null
        private set
    var pickerTime: ReverbTimeValue? = null
    var hourFormat: Int = FORMAT_AUTO

    val use24HourClock: Boolean
        get() = when (hourFormat) {
            FORMAT_24H -> true
            FORMAT_12H -> false
            else -> DateFormat.is24HourFormat(context)
        }

    init {
        layoutResource = R.layout.preference_reverb
        val attributes = context.obtainStyledAttributes(attrs, R.styleable.ReverbTimePreference, defStyleAttr, defStyleRes)
        try {
            hourFormat = attributes.getInt(R.styleable.ReverbTimePreference_reverbHourFormat, FORMAT_AUTO)
        } finally { attributes.recycle() }
    }

    override fun onGetDefaultValue(array: TypedArray, index: Int): Any? = array.getString(index)

    override fun onSetInitialValue(defaultValue: Any?) {
        // Reading old/imported values must not rewrite settings or apply a pending editor draft.
        time = ReverbTimeValue.parse(getPersistedString(defaultValue as? String))
        notifyChanged()
    }

    fun setTime(value: ReverbTimeValue) {
        time = value
        persistString(value.encode())
        notifyChanged()
    }

    fun initialTime(): ReverbTimeValue = time ?: pickerTime ?: Calendar.getInstance().let {
        ReverbTimeValue(it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE))
    }

    override fun getSummary(): CharSequence? {
        val current = time ?: return super.getSummary()
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, current.hour)
            set(Calendar.MINUTE, current.minute)
            set(Calendar.SECOND, 0)
        }
        // The original summary follows the device's locale/time format, independently of picker mode.
        return DateFormat.getTimeFormat(context).format(calendar.time)
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this)
    }

    companion object {
        const val FORMAT_AUTO = 0
        const val FORMAT_12H = 1
        const val FORMAT_24H = 2
    }
}
