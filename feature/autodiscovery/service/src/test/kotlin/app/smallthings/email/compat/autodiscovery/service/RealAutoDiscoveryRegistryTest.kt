package app.smallthings.email.compat.autodiscovery.service

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRunnable
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import app.smallthings.email.core.common.mail.EmailAddress

class RealAutoDiscoveryRegistryTest {

    @Test
    fun `getAutoDiscoveries should return given discoveries`() {
        val autoDiscoveries = listOf(
            TestAutoDiscovery(),
            TestAutoDiscovery(),
        )
        val testSubject = RealAutoDiscoveryRegistry(autoDiscoveries)

        val result = testSubject.getAutoDiscoveries()

        assertThat(result).isEqualTo(autoDiscoveries)
    }

    private class TestAutoDiscovery : AutoDiscovery {
        override fun initDiscovery(email: EmailAddress): List<AutoDiscoveryRunnable> {
            return emptyList()
        }
    }
}
