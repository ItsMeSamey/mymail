package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType.OAuth2
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType.PasswordCleartext
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType.PasswordEncrypted
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryService
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ProviderAuthenticationPlanTest {
    @Test
    fun selectEachServerIndependentlyPreservingOrderTrustAndUnchangedSettings() = runTest {
        val offers = listOf(
            emptyList(), listOf(PasswordEncrypted), listOf(OAuth2, OAuth2),
            listOf(OAuth2, PasswordEncrypted, OAuth2, PasswordCleartext, PasswordEncrypted),
        )
        val profile = OAuthConfiguration("fixture", emptyList(), "", "", "")
        for (incomingOffer in offers) for (outgoingOffer in offers) for (mask in 0..3) {
            val input = fixture(incomingOffer, outgoingOffer)
            val lookup = mutableListOf<String>()
            val service = object : AutoDiscoveryService {
                override suspend fun discover(email: EmailAddress) = input
            }
            val discovery = GetAutoDiscovery(service) { host ->
                lookup.add(host)
                when (host) {
                    "in.example.invalid" -> profile.takeIf { mask and 1 != 0 }
                    "out.example.invalid" -> profile.takeIf { mask and 2 != 0 }
                    else -> error("Unknown fixture host")
                }
            }
            val result = discovery.execute("fixture@example.invalid")
            assertEquals(buildList {
                if (OAuth2 in incomingOffer) add("in.example.invalid")
                if (OAuth2 in outgoingOffer) add("out.example.invalid")
            }, lookup)
            val incoming = incomingOffer.filter { it != OAuth2 || mask and 1 != 0 }
            val outgoing = outgoingOffer.filter { it != OAuth2 || mask and 2 != 0 }
            if (incoming.isEmpty() || outgoing.isEmpty()) {
                assertSame(AutoDiscoveryResult.NoUsableSettingsFound, result)
            } else {
                assertEquals(fixture(incoming, outgoing), result)
                if (incoming == incomingOffer && outgoing == outgoingOffer) assertSame(input, result)
            }
        }
    }

    private fun fixture(incoming: List<AuthenticationType>, outgoing: List<AuthenticationType>) =
        AutoDiscoveryResult.Settings(
            ImapServerSettings("in.example.invalid".toHostname(), 993.toPort(), ConnectionSecurity.TLS, incoming, "fixture"),
            SmtpServerSettings("out.example.invalid".toHostname(), 465.toPort(), ConnectionSecurity.TLS, outgoing, "fixture"),
            isTrusted = false, source = "fixture",
        )
}
