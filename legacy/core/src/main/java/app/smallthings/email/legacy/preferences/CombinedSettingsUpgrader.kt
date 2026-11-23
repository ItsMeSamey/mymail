package app.smallthings.email.legacy.preferences

fun interface CombinedSettingsUpgrader {
    fun upgrade(account: ValidatedSettings.Account): ValidatedSettings.Account
}
