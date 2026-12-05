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
import android.widget.EditText
import android.widget.RadioButton
import android.view.accessibility.AccessibilityNodeInfo
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MaterialActionButton
import app.smallthings.email.android.R
import java.text.DateFormatSymbols
import java.text.NumberFormat

/** Native numeric fields keep raw drafts/selection; only validated confirmation reaches preferences. */
internal class NativeSettingsTimeEditor(
    context: Context,
    initialValue: ReverbTimeValue,
    use24Hour: Boolean,
    restored: Bundle?,
    private val onValidDraft: (ReverbTimeValue) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private val locale = resources.configuration.locales[0]
    private val use24Hour = restored?.getBoolean("format24", use24Hour) ?: use24Hour
    private var afternoon = restored?.getBoolean("afternoon") ?: (initialValue.hour >= 12)
    private var showErrors = restored?.getBoolean("showErrors") ?: false
    private var closed = false
    private var binding = true
    private val hour = EditText(context).apply { id = R.id.settings_time_hour_input }
    private val minute = EditText(context).apply { id = R.id.settings_time_minute_input }
    private fun field(input: EditText, title: Int) = MailFormEditor(context, context.getString(title), input,
        android.R.style.TextAppearance_Material_Caption, android.R.style.TextAppearance_Material_Body1)
    private val hourField = field(hour, R.string.settings_time_hour)
    private val minuteField = field(minute, R.string.settings_time_minute)
    private val fields = MailFormGroup(context).apply { addView(hourField); addView(minuteField) }
    private val periodButtons = if (this.use24Hour) emptyList() else List(2) { index ->
        MaterialActionButton(context, MaterialActionButton.Role.TONAL) {
            if (!closed && isEnabled && isAttachedToWindow && hasWindowFocus()) {
                afternoon = index == 1
                bindPeriod()
                if (showErrors) showValidation()
                currentValue()?.let(onValidDraft)
            }
        }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = host.isSelected
                }
            }
        }
    }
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
        addView(fields, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (periodButtons.isNotEmpty()) addView(LinearLayout(context).apply {
            periodButtons.forEach { addView(it, LayoutParams(0, -2, 1f)) }
        }, LayoutParams(-1, -2))
        configureField(hour, R.id.settings_time_hour_input, EditorInfo.IME_ACTION_NEXT)
        configureField(minute, R.id.settings_time_minute_input, EditorInfo.IME_ACTION_DONE)
        hour.nextFocusForwardId = minute.id
        val displayedHour = if (this.use24Hour) initialValue.hour else (initialValue.hour % 12).takeIf { it != 0 } ?: 12
        hour.setText(restored?.getString("hour") ?: format(displayedHour, if (this.use24Hour) 2 else 1))
        minute.setText(restored?.getString("minute") ?: format(initialValue.minute, 2))
        restoreSelection(hour, restored, "hour")
        restoreSelection(minute, restored, "minute")
        hour.addTextChangedListener(watcher)
        minute.addTextChangedListener(watcher)
        binding = false
        bindAppearance()
        when (restored?.getInt("focus")) {
            hour.id -> hour.requestFocus()
            minute.id -> minute.requestFocus()
        }
        if (showErrors) showValidation()
    }

    private fun configureField(field: EditText, id: Int, imeAction: Int) {
        field.apply {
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

    private fun restoreSelection(field: EditText, state: Bundle?, prefix: String) {
        val length = field.text?.length ?: 0
        val start = (state?.getInt(prefix + "Start", length) ?: length).coerceIn(0, length)
        val end = (state?.getInt(prefix + "End", start) ?: start).coerceIn(0, length)
        field.setSelection(start, end)
    }

    fun currentValue(): ReverbTimeValue? = ReverbTimeValue.fromDisplay(
        hour.text?.toString().orEmpty(), minute.text?.toString().orEmpty(), use24Hour, afternoon,
    )

    fun validate(): ReverbTimeValue? {
        showErrors = true
        showValidation()
        return currentValue()
    }

    private fun showValidation() {
        val displayedHour = ReverbTimeValue.localizedInt(hour.text?.toString().orEmpty())
        val displayedMinute = ReverbTimeValue.localizedInt(minute.text?.toString().orEmpty())
        val hourRange = if (use24Hour) 0..23 else 1..12
        hourField.setError(if (displayedHour != null && displayedHour in hourRange) null else context.getString(
            R.string.settings_time_range, hourRange.first, hourRange.last,
        ))
        minuteField.setError(if (displayedMinute != null && displayedMinute in 0..59) null else context.getString(R.string.settings_time_range, 0, 59))
    }

    fun bindEnabled(enabled: Boolean) {
        isEnabled = enabled
        hourField.setEditorEnabled(enabled)
        minuteField.setEditorEnabled(enabled)
        bindPeriod()
    }

    fun bindAppearance() {
        val palette = context.nativeReaderPalette()
        val error = context.nativeErrorColor()
        fields.bindPalette(palette, context.nativeThemeIsDark())
        hourField.bindPalette(palette, error)
        minuteField.bindPalette(palette, error)
        bindPeriod()
    }

    private fun bindPeriod() {
        val labels = DateFormatSymbols(locale).amPmStrings
        periodButtons.forEachIndexed { index, button ->
            val selected = afternoon == (index == 1)
            button.isSelected = selected
            button.setLeadingIcon(if (selected) context.getDrawable(R.drawable.ic_check) else null)
            button.bind(labels[index], isEnabled, context.nativeThemeIsDark())
        }
    }

    fun saveState(): Bundle = Bundle().apply {
        putBoolean("format24", use24Hour)
        putBoolean("afternoon", afternoon)
        putBoolean("showErrors", showErrors)
        putString("hour", hour.text?.toString())
        putString("minute", minute.text?.toString())
        putInt("hourStart", hour.selectionStart)
        putInt("hourEnd", hour.selectionEnd)
        putInt("minuteStart", minute.selectionStart)
        putInt("minuteEnd", minute.selectionEnd)
        putInt("focus", when {
            hour.hasFocus() -> hour.id
            minute.hasFocus() -> minute.id
            else -> View.NO_ID
        })
    }

    override fun close() {
        if (closed) return
        closed = true
        hour.removeTextChangedListener(watcher)
        minute.removeTextChangedListener(watcher)
        periodButtons.forEach(MaterialActionButton::close)
    }
}
