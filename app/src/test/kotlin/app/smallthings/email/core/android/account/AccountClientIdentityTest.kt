package app.smallthings.email.core.android.account

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import org.junit.Test

class AccountClientIdentityTest {
    @Test
    fun `missing and legacy default profiles materialize the inherited identity`() {
        listOf(null, "", "default").forEach { key ->
            val extras = key?.let { mapOf("clientIdPresetKey" to it) }.orEmpty()
            assertThat(concreteClientIdentityExtras(extras, "thunderbird_desktop")["clientIdPresetKey"])
                .isEqualTo("thunderbird_desktop")
        }
    }

    @Test
    fun `explicit custom client fields remain byte for byte unchanged`() {
        val extras = mapOf(
            "clientIdPresetKey" to "custom",
            "clientIdCustomName" to "Private Mail",
            "clientIdCustomVersion" to "1",
            "clientIdOauthClientId" to "registered-client",
            "clientIdOauthRedirectUri" to "app.test:/callback",
            "unrelated" to "preserved",
        )
        assertThat(concreteClientIdentityExtras(extras, "thunderbird_desktop")).isSameInstanceAs(extras)
    }

    @Test
    fun `new mailbox has a concrete mobile identity and initialization is idempotent`() {
        val first = concreteClientIdentityExtras(emptyMap())
        assertThat(first["clientIdPresetKey"]).isEqualTo("thunderbird_mobile")
        assertThat(concreteClientIdentityExtras(first, "thunderbird_desktop")).isSameInstanceAs(first)
    }
}
