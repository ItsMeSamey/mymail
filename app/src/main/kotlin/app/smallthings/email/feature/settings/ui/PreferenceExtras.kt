package app.smallthings.email.legacy.ui.settings

import androidx.preference.Preference

inline fun Preference.onClick(crossinline action: () -> Unit) = setOnPreferenceClickListener {
    action()
    true
}

fun Preference?.remove() = this?.parent?.removePreference(this)
