package app.smallthings.email.legacy.ui.settings.general

/** Keep current/restored links to the two retired sections pointed at their surviving controls. */
internal fun canonicalGeneralSettingsRoot(rootKey: String?): String? = when (rootKey) {
    "notification_preferences", "privacy_preferences" -> "interaction_preferences"
    else -> rootKey
}
