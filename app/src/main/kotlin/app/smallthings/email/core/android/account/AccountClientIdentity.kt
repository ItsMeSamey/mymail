package app.smallthings.email.core.android.account

import app.smallthings.email.core.preference.clientid.ClientIdPreference
import app.smallthings.email.legacy.mail.ServerSettings

/** Materializes a former inherited profile without changing explicit or custom client settings. */
fun ServerSettings.withConcreteClientIdentity(
    inheritedPresetKey: String = ClientIdPreference.EMAIL_MOBILE_KEY,
): ServerSettings = copy(extra = concreteClientIdentityExtras(extra, inheritedPresetKey))

fun concreteClientIdentityExtras(
    extras: Map<String, String?>,
    inheritedPresetKey: String = ClientIdPreference.EMAIL_MOBILE_KEY,
): Map<String, String?> {
    val selected = extras["clientIdPresetKey"]
    if (!selected.isNullOrBlank() && selected != "default") return extras
    val concrete = if (inheritedPresetKey == ClientIdPreference.EMAIL_DESKTOP_KEY) {
        ClientIdPreference.EMAIL_DESKTOP_KEY
    } else {
        ClientIdPreference.EMAIL_MOBILE_KEY
    }
    return extras + ("clientIdPresetKey" to concrete)
}
