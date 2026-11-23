package app.smallthings.email.legacy.mail.store.imap

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class ClientIdentityResolutionTest {
    private val fallback = ImapClientInfo("Mail", "1")

    @Test
    fun `disabled client info stays disabled for every profile`() {
        listOf(null, ClientIdPresets.DEFAULT_KEY, ClientIdPresets.CUSTOM_KEY,
            ClientIdPresets.EMAIL_MOBILE.key, ClientIdPresets.EMAIL_DESKTOP.key).forEach {
            assertThat(resolve(false, it, "Client", "1")).isNull()
        }
    }

    @Test
    fun `default and missing account profiles inherit global identity`() {
        listOf(null, "", ClientIdPresets.DEFAULT_KEY).forEach {
            assertThat(resolve(accountKey = it)).isEqualTo(ImapClientInfo("Thunderbird for Android", "133.0"))
            assertThat(resolve(accountKey = it, globalKey = ClientIdPresets.EMAIL_DESKTOP.key))
                .isEqualTo(ImapClientInfo("Thunderbird", "128.0"))
        }
    }

    @Test
    fun `explicit account identity overrides the global selection`() {
        assertThat(resolve(accountKey = ClientIdPresets.EMAIL_DESKTOP.key))
            .isEqualTo(ImapClientInfo("Thunderbird", "128.0"))
    }

    @Test
    fun `unknown explicit identity does not silently expose a different client`() {
        assertThat(resolve(accountKey = "unknown")).isNull()
        assertThat(resolve(accountKey = "unknown", globalKey = null)).isNull()
        assertThat(resolve(globalKey = null)).isEqualTo(fallback)
    }

    @Test
    fun `valid custom identity is preserved`() {
        assertThat(resolve(accountKey = ClientIdPresets.CUSTOM_KEY, name = "Private Mail", version = "2.0"))
            .isEqualTo(ImapClientInfo("Private Mail", "2.0"))
    }

    @Test
    fun `invalid custom identity never silently exposes another identity`() {
        listOf(null, "", " ", "bad\r\nname", "bad\u0000name", "bad\u007fname", "x".repeat(257)).forEach {
            assertThat(resolve(accountKey = ClientIdPresets.CUSTOM_KEY, name = it, version = "1")).isNull()
            assertThat(resolve(accountKey = ClientIdPresets.CUSTOM_KEY, name = "Client", version = it)).isNull()
        }
    }

    private fun resolve(
        enabled: Boolean = true,
        accountKey: String? = null,
        name: String? = null,
        version: String? = null,
        globalKey: String? = ClientIdPresets.EMAIL_MOBILE.key,
    ) = resolveImapClientInfo(
        isSendClientInfo = enabled,
        perAccountPresetKey = accountKey,
        perAccountCustomName = name,
        perAccountCustomVersion = version,
        defaultPresetKey = globalKey,
        defaultClientInfo = fallback,
    )
}
