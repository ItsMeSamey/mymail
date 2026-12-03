package app.smallthings.email.legacy.account

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import kotlin.test.Test
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.common.mail.Protocols

class DefaultDeletePolicyProviderTest {
    private val deletePolicyProvider = DefaultDeletePolicyProvider()

    @Test
    fun `getDeletePolicy with IMAP should return ON_DELETE`() {
        val result = deletePolicyProvider.getDeletePolicy(Protocols.IMAP)

        assertThat(result).isEqualTo(DeletePolicy.ON_DELETE)
    }

    @Test
    fun `getDeletePolicy with POP3 should return ON_DELETE`() {
        val result = deletePolicyProvider.getDeletePolicy(Protocols.POP3)

        assertThat(result).isEqualTo(DeletePolicy.ON_DELETE)
    }

    @Test
    fun `getDeletePolicy with demo should return ON_DELETE`() {
        val result = deletePolicyProvider.getDeletePolicy("demo")

        assertThat(result).isEqualTo(DeletePolicy.ON_DELETE)
    }

    @Test
    fun `getDeletePolicy with SMTP should fail`() {
        assertFailure {
            deletePolicyProvider.getDeletePolicy(Protocols.SMTP)
        }.isInstanceOf<AssertionError>()
    }
}
