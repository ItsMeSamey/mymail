package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import java.text.DateFormatSymbols
import java.text.NumberFormat
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeLabeledTextField

/** Native numeric fields keep raw drafts/selection; only validated confirmation reaches preferences. */
internal class NativeSettingsTimeEditor(
    context: Context,
    initialValue: ReverbTimeValue,
    use24Hour: Boolean,
    restored: Bundle?,
    private val onValidDraft: (ReverbTimeValue) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val initial = context.reverbUiEnvironment()
    private val locale = resources.configuration.locales[0]
    private val use24Hour = restored?.getBoolean("format24", use24Hour) ?: use24Hour
    private var afternoon = restored?.getBoolean("afternoon") ?: (initialValue.hour >= 12)
    private var showErrors = restored?.getBoolean("showErrors") ?: false
    private var closed = false
    private var binding = true
    private val hour = initial.appearance.joinedFields.createField(
        context, initial.colors, context.getString(R.string.settings_time_hour),
    )
    private val minute = initial.appearance.joinedFields.createField(
        context, initial.colors, context.getString(R.string.settings_time_minute),
    )
    private val fields = initial.appearance.joinedFields.createGroup(context, initial.colors, hour, minute)
    private val period = if (this.use24Hour) null else initial.appearance.settingsSelectors.createSegmentedControl(
        context, initial.colors.settingsControls, initial.textDensity.density,
        inputAllowed = { !closed && isEnabled && isAttachedToWindow },
    )
    private val periodTarget = period?.let { ReverbSegmentedTouchTarget(context, it) { !closed && isEnabled } }
    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(text: Editable?) {
            if (!binding && !closed) {
                if (showErrors) showValidation()
                currentValue()?.let(onValidDraft)
            }
        }
    }

    init {
        orientation = VERTICAL
        filterTouchesWhenObscured = true
        addView(fields.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        periodTarget?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        configureField(hour, R.id.settings_time_hour_input, EditorInfo.IME_ACTION_NEXT)
        configureField(minute, R.id.settings_time_minute_input, EditorInfo.IME_ACTION_DONE)
        hour.editor.nextFocusForwardId = minute.editor.id
        val displayedHour = if (this.use24Hour) initialValue.hour else (initialValue.hour % 12).takeIf { it != 0 } ?: 12
        hour.editor.setText(restored?.getString("hour") ?: format(displayedHour, if (this.use24Hour) 2 else 1))
        minute.editor.setText(restored?.getString("minute") ?: format(initialValue.minute, 2))
        restoreSelection(hour, restored, "hour")
        restoreSelection(minute, restored, "minute")
        period?.onSelectionRequest = { id ->
            if (!closed && isEnabled && id in listOf("am", "pm")) {
                afternoon = id == "pm"
                bindPeriod()
                if (showErrors) showValidation()
                currentValue()?.let(onValidDraft)
                true
            } else false
        }
        hour.editor.addTextChangedListener(watcher)
        minute.editor.addTextChangedListener(watcher)
        binding = false
        bindAppearance()
        when (restored?.getInt("focus")) {
            hour.editor.id -> hour.editor.requestFocus()
            minute.editor.id -> minute.editor.requestFocus()
        }
        if (showErrors) showValidation()
    }

    private fun configureField(field: NativeLabeledTextField, id: Int, imeAction: Int) {
        field.editor.apply {
            this.id = id
            inputType = InputType.TYPE_CLASS_NUMBER
            keyListener = DigitsKeyListener.getInstance(locale, false, false)
            imeOptions = imeAction or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            filterTouchesWhenObscured = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
    }

    private fun format(value: Int, digits: Int): String = NumberFormat.getIntegerInstance(locale).apply {
        isGroupingUsed = false
        minimumIntegerDigits = digits
    }.format(value)

    private fun restoreSelection(field: NativeLabeledTextField, state: Bundle?, prefix: String) {
        val length = field.editor.text?.length ?: 0
        val start = (state?.getInt(prefix + "Start", length) ?: length).coerceIn(0, length)
        val end = (state?.getInt(prefix + "End", start) ?: start).coerceIn(0, length)
        field.editor.setSelection(start, end)
    }

    fun currentValue(): ReverbTimeValue? = ReverbTimeValue.fromDisplay(
        hour.editor.text?.toString().orEmpty(), minute.editor.text?.toString().orEmpty(), use24Hour, afternoon,
    )

    fun validate(): ReverbTimeValue? {
        showErrors = true
        showValidation()
        return currentValue()
    }

    private fun showValidation() {
        val displayedHour = ReverbTimeValue.localizedInt(hour.editor.text?.toString().orEmpty())
        val displayedMinute = ReverbTimeValue.localizedInt(minute.editor.text?.toString().orEmpty())
        val hourRange = if (use24Hour) 0..23 else 1..12
        hour.setError(if (displayedHour != null && displayedHour in hourRange) null else context.getString(
            R.string.settings_time_range, hourRange.first, hourRange.last,
        ))
        minute.setError(if (displayedMinute != null && displayedMinute in 0..59) null else context.getString(R.string.settings_time_range, 0, 59))
    }

    fun bindEnabled(enabled: Boolean) {
        isEnabled = enabled
        hour.isEnabled = enabled
        hour.editor.isEnabled = enabled
        minute.isEnabled = enabled
        minute.editor.isEnabled = enabled
        period?.isEnabled = enabled
        periodTarget?.isEnabled = enabled
    }

    fun bindAppearance() {
        fields.bindPalette(context.nativeColorScheme())
        bindPeriod()
    }

    private fun bindPeriod() {
        val control = period ?: return
        val labels = DateFormatSymbols(locale).amPmStrings
        control.bind(
            listOf(NativeChoice("am", labels[0]), NativeChoice("pm", labels[1])),
            if (afternoon) "pm" else "am", context.nativeColorScheme().settingsControls, resources.displayMetrics.density,
        )
    }

    fun saveState(): Bundle = Bundle().apply {
        putBoolean("format24", use24Hour)
        putBoolean("afternoon", afternoon)
        putBoolean("showErrors", showErrors)
        putString("hour", hour.editor.text?.toString())
        putString("minute", minute.editor.text?.toString())
        putInt("hourStart", hour.editor.selectionStart)
        putInt("hourEnd", hour.editor.selectionEnd)
        putInt("minuteStart", minute.editor.selectionStart)
        putInt("minuteEnd", minute.editor.selectionEnd)
        putInt("focus", when {
            hour.editor.hasFocus() -> hour.editor.id
            minute.editor.hasFocus() -> minute.editor.id
            else -> View.NO_ID
        })
    }

    override fun close() {
        if (closed) return
        closed = true
        hour.editor.removeTextChangedListener(watcher)
        minute.editor.removeTextChangedListener(watcher)
        periodTarget?.close()
    }
}
