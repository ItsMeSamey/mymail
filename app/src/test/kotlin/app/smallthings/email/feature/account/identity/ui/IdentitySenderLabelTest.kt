package app.smallthings.email.legacy.ui.identity

import app.smallthings.email.core.android.account.Identity
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class IdentitySenderLabelTest {
    @Test
    fun senderLabelShowsOnlyTheAddress() {
        val address = "sender@example.invalid"
        val identities = listOf(
            Identity(name = "Display name", description = "Secondary sender", email = address),
            Identity(name = address, description = address, email = address),
            Identity(email = address),
        )
        for (identity in identities) {
            assertThat(identity.senderAddressLabel).isEqualTo(address)
        }
    }

    @Test
    fun paddingOnlyChangesTheLabelNotTheSelectedAddress() {
        val raw = "\u00a0sender@example.invalid\t"
        val identity = Identity(email = raw)
        assertThat(identity.senderAddressLabel).isEqualTo("sender@example.invalid")
        assertThat(identity.email).isEqualTo(raw)
    }

    @Test
    fun incompleteIdentitiesHaveNoSenderAddress() {
        for (value in listOf(null, "", "  ")) {
            assertThat(Identity(name = "Name", email = value).senderAddressLabel).isEqualTo("")
        }
    }
}
