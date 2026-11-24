package app.smallthings.email.legacy.backend

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.backend.api.Backend
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class BackendManagerTest {
    @Test
    fun destructiveFactoryUsesConfirmedSnapshotWhileRegisteredAccountChangesAndChangesBack() {
        val confirmed = FakeLegacyAccount.create()
        val replacement = confirmed.copy(incomingServerSettings = confirmed.incomingServerSettings.copy(host = "other.invalid"))
        var registered = confirmed
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findById(confirmed.id)).thenAnswer { registered }
        var usedAccount: LegacyAccount? = null
        val factory = object : BackendFactory, SnapshotFolderDeleteFactory {
            override fun createBackend(accountId: AccountId): Backend = error("Ordinary factory must not run")

            override fun deleteAllMessages(account: LegacyAccount, folderServerId: String) {
                registered = replacement
                assertSame(replacement, accounts.findById(confirmed.id))
                usedAccount = account
                registered = confirmed
            }
        }
        val manager = BackendManager(mapOf(confirmed.incomingServerSettings.type to factory), accounts)
        assertTrue(manager.deleteAllMessages(confirmed, "Trash"))
        assertSame(confirmed, usedAccount)
        assertSame(confirmed, registered)
    }

    @Test
    fun ordinaryBackendFactoriesCannotReplayDestructiveCommands() {
        val confirmed = FakeLegacyAccount.create()
        val manager = BackendManager(mapOf(confirmed.incomingServerSettings.type to mock<BackendFactory>()), mock())
        assertFalse(manager.deleteAllMessages(confirmed, "Trash"))
    }
}
