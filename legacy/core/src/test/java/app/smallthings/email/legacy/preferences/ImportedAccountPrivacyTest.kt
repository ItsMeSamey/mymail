package app.smallthings.email.legacy.preferences

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class ImportedAccountPrivacyTest {
    @Test
    fun `account only import inherits immutable globals from its own backup`() {
        val rawGlobal = mutableMapOf("hideUserAgent" to "true", "hideTimeZone" to "true",
            "client_id_preset_key" to "thunderbird_desktop")
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(rawGlobal)
        rawGlobal["hideUserAgent"] = "false"
        rawGlobal["client_id_preset_key"] = "thunderbird_mobile"
        val imported = defaults.apply(account(), null)
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(true)
        assertThat(imported.settings["hideTimeZone"]).isEqualTo(true)
        assertThat(imported.incoming.extras["clientIdPresetKey"]).isEqualTo("thunderbird_desktop")
        assertThat(defaults.apply(imported, null)).isEqualTo(imported)
    }

    @Test
    fun `explicit account false wins over inherited true and upgrader defaults`() {
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(mapOf("hideUserAgent" to "true"))
        val first = defaults.apply(account(), mapOf("hideUserAgent" to "false", "hideTimeZone" to "true"))
        val second = defaults.apply(account(), mapOf("hideUserAgent" to "true", "hideTimeZone" to "false"))
        assertThat(first.settings["hideUserAgent"]).isEqualTo(false)
        assertThat(first.settings["hideTimeZone"]).isEqualTo(true)
        assertThat(second.settings["hideUserAgent"]).isEqualTo(true)
        assertThat(second.settings["hideTimeZone"]).isEqualTo(false)
    }

    @Test
    fun `present invalid boolean uses validator default instead of inheritance`() {
        val defaults = ImportedAccountPrivacy.fromGlobalSettings(mapOf("hideUserAgent" to "true"))
        val imported = defaults.apply(account(), mapOf("hideUserAgent" to "invalid"))
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(false)
    }

    @Test
    fun `custom registration extras and unrelated settings survive import`() {
        val extras = mapOf("clientIdPresetKey" to "custom", "clientIdCustomName" to "Private Mail",
            "clientIdCustomVersion" to "1", "clientIdOauthClientId" to "registered-client",
            "clientIdOauthRedirectUri" to "app.test:/callback", "nullable-extra" to null)
        val original = account().let { it.copy(incoming = it.incoming.copy(extras = extras)) }
        val imported = ImportedAccountPrivacy.fromGlobalSettings(
            mapOf("client_id_preset_key" to "thunderbird_desktop"),
        ).apply(original, null)
        assertThat(imported.incoming.extras).isEqualTo(extras)
        assertThat(imported.settings["opaque-setting"]).isEqualTo("preserved")
        assertThat(imported.outgoing).isEqualTo(original.outgoing)
    }

    @Test
    fun `backup without legacy globals gets concrete mailbox defaults`() {
        val imported = ImportedAccountPrivacy.fromGlobalSettings(null).apply(account(), null)
        assertThat(imported.settings["hideUserAgent"]).isEqualTo(false)
        assertThat(imported.settings["hideTimeZone"]).isEqualTo(false)
        assertThat(imported.incoming.extras["clientIdPresetKey"]).isEqualTo("thunderbird_mobile")
    }

    private fun account(): ValidatedSettings.Account {
        val server = ValidatedSettings.Server("imap", emptyMap(), emptyMap())
        return ValidatedSettings.Account(
            uuid = "synthetic-account", name = "Account", incoming = server, outgoing = server.copy(type = "smtp"),
            settings = mapOf("hideUserAgent" to false, "hideTimeZone" to false, "opaque-setting" to "preserved"),
            identities = emptyList(), folders = emptyList(),
        )
    }
}
