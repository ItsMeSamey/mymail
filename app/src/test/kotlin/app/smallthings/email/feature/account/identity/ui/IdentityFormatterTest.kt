package app.smallthings.email.legacy.ui.identity

import app.smallthings.email.core.android.account.Identity
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class IdentityFormatterTest {
    private val formatter = IdentityFormatter()

    @Test
    fun senderLabelShowsOnlyTheAddress() {
        val address = "sender@example.invalid"
        val identities = listOf(
            Identity(name = "Display name", description = "Secondary sender", email = address),
            Identity(name = address, description = address, email = address),
            Identity(email = address),
        )
        for (identity in identities) {
            assertThat(formatter.getDisplayName(identity)).isEqualTo(address)
        }
    }

    @Test
    fun incompleteIdentitiesHaveNoSenderAddress() {
        for (value in listOf(null, "", "  ")) {
            assertThat(formatter.getDisplayName(Identity(name = "Name", email = value))).isEqualTo("")
        }
    }
}
