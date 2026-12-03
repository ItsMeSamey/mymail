package app.smallthings.email.legacy.ui.settings.general

import android.content.res.Resources
import app.smallthings.email.android.R

internal const val LANGUAGE_SETTING_KEY = "language"

internal fun supportedAppLanguages(resources: Resources): Map<String, String> {
    val supported = resources.getStringArray(R.array.supported_languages).toSet()
    return resources.getStringArray(R.array.language_values)
        .zip(resources.getStringArray(R.array.language_entries))
        .filter { (value, _) -> value in supported }
        .toMap()
}
