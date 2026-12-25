package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ImportedAuthorizationWriterTest {
    @Test fun newerAuthorizationWhileBrowserIsOpenIsPreserved() = runBlocking {
        val captured = account()
        val harness = harness(captured)
        harness.current = captured.copy(oAuthState = "newer-authorization")

        assertFalse(harness.manager.saveImportedAuthorization(captured, "stale-browser-response"))
        assertEquals("newer-authorization", harness.current?.oAuthState)
    }

    @Test fun changedClientProfileWhileExchangeIsPendingRejectsOldResponse() = runBlocking {
        val captured = account()
        val harness = harness(captured)
        val changed = captured.copy(incomingServerSettings = captured.incomingServerSettings.copy(
            extra = ImapStoreSettings.createExtra(
                autoDetectNamespace = true, pathPrefix = null, useCompression = true, sendClientInfo = true, clientIdPresetKey = "thunderbird_desktop",
            ),
        ))
        harness.current = changed

        assertFalse(harness.manager.saveImportedAuthorization(captured, "stale-browser-response"))
        assertEquals(changed, harness.current)
    }

    @Test fun changedServerOrEmailIdentityRejectsOldResponse() = runBlocking {
        val captured = account()
        for (changed in listOf(
            captured.copy(email = "other@example.com"),
            captured.copy(incomingServerSettings = captured.incomingServerSettings.copy(host = "other.example.com")),
            captured.copy(outgoingServerSettings = captured.outgoingServerSettings.copy(port = 465)),
        )) {
            val harness = harness(changed)
            assertFalse(harness.manager.saveImportedAuthorization(captured, "stale-browser-response"))
            assertEquals(changed, harness.current)
        }
    }

    @Test fun removedAccountIsNotReportedAsSaved() = runBlocking {
        val captured = account()
        val harness = harness(captured)
        harness.current = null

        assertFalse(harness.manager.saveImportedAuthorization(captured, "new-authorization"))
        assertEquals(null, harness.current)
    }

    @Test fun matchingAuthorizationSavesWithoutRevertingUnrelatedAccountChanges() = runBlocking {
        val captured = account()
        val harness = harness(captured.copy(name = "Updated display name"))

        assertTrue(harness.manager.saveImportedAuthorization(captured, "new-authorization"))
        assertEquals("new-authorization", harness.current?.oAuthState)
        assertEquals("Updated display name", harness.current?.name)
    }

    private suspend fun harness(initial: LegacyAccount): Harness {
        val result = Harness(mock(), initial)
        whenever(result.manager.update(any(), any())).thenAnswer { invocation ->
            result.current?.let { current ->
                invocation.getArgument<(LegacyAccount) -> LegacyAccount>(1)(current).also { result.current = it }
            }
        }
        return result
    }

    private class Harness(val manager: LegacyAccountManager, var current: LegacyAccount?)

    private fun account(): LegacyAccount {
        val incoming = ServerSettings(
            type = "imap", host = "imap.example.com", port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED, authenticationType = AuthType.XOAUTH2,
            username = "mail@example.com", password = null, clientCertificateAlias = null,
            extra = ImapStoreSettings.createExtra(
                autoDetectNamespace = true, pathPrefix = null, useCompression = true, sendClientInfo = true, clientIdPresetKey = "thunderbird_mobile",
            ),
        )
        return LegacyAccount(
            id = AccountId(Uuid.parse("8dca0a31-aaf0-4e51-a264-cce0ca94f203")),
            name = "Mail", email = "mail@example.com", profile = mock(),
            incomingServerSettings = incoming,
            outgoingServerSettings = incoming.copy(type = "smtp", host = "smtp.example.com", port = 587),
            oAuthState = "captured-authorization", identities = emptyList(),
        )
    }
}
