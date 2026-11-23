package app.smallthings.email.legacy.crypto

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.android.account.Identity
import org.junit.Test

class OpenPgpApiHelperTest {

    @Test
    fun buildUserId_withName_shouldCreateOpenPgpAccountName() {
        val identity = Identity(
            email = "user@domain.com",
            name = "Name",
        )

        val result = OpenPgpApiHelper.buildUserId(identity)

        assertThat(result).isEqualTo("Name <user@domain.com>")
    }

    @Test
    fun buildUserId_withoutName_shouldCreateOpenPgpAccountName() {
        val identity = Identity(
            email = "user@domain.com",
        )

        val result = OpenPgpApiHelper.buildUserId(identity)

        assertThat(result).isEqualTo("<user@domain.com>")
    }
}
