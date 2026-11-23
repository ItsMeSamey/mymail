package app.smallthings.email.core.preference.clientid

data class ClientIdPreference(
    val presetKey: String = EMAIL_MOBILE_KEY,
) {
    companion object {
        const val MOBILE_USER_AGENT = "Thunderbird for Android"
        const val DESKTOP_USER_AGENT = "Thunderbird"
        const val EMAIL_MOBILE_KEY = "thunderbird_mobile"
        const val EMAIL_DESKTOP_KEY = "thunderbird_desktop"
    }
}
