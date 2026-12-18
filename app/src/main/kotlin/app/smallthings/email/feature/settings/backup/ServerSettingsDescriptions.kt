package app.smallthings.email.legacy.preferences

/**
 * Contains information to validate imported server settings with a given content version, and to upgrade those server
 * settings to the latest content version.
 */
@Suppress("MagicNumber")
internal object ServerSettingsDescriptions {
    const val HOST = "host"
    const val PORT = "port"
    const val CONNECTION_SECURITY = "connectionSecurity"
    const val AUTHENTICATION_TYPE = "authenticationType"
    const val USERNAME = "username"
    const val PASSWORD = "password"
    const val CLIENT_CERTIFICATE_ALIAS = "clientCertificateAlias"

    val SETTINGS: SettingsDescriptions = Settings.descriptions(4)

    val UPGRADERS: Map<Int, SettingsUpgrader> = BackupPolicy.hooks(4)
}
