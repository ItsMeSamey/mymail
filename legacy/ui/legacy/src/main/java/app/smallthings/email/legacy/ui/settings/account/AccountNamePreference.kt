package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.text.InputFilter
import android.util.AttributeSet
import android.widget.EditText
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.general.bindNative

class AccountNamePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : EditTextPreference(context, attrs) {
    init {
        layoutResource = R.layout.preference_reverb
        setOnPreferenceChangeListener { _, value ->
            value is String && validationError(value) == null
        }
    }

    internal fun configureEditor(editor: EditText) {
        editor.setSingleLine(true)
        editor.filters += InputFilter.LengthFilter(MAX_NAME_LENGTH)
    }

    internal fun validationError(value: CharSequence): String? =
        if (value.isBlank() || value.length > MAX_NAME_LENGTH) {
            context.getString(R.string.account_settings_account_name_error, MAX_NAME_LENGTH)
        } else {
            null
        }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }

    private companion object {
        const val MAX_NAME_LENGTH = 254
    }
}
