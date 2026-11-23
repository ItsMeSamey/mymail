package app.smallthings.email.legacy.controller

import assertk.assertThat
import assertk.assertions.containsExactly
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.LegacyFolderIdFactory
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import org.junit.Test

class UnifiedFolderSynchronizerTest {
    private val firstAccount = createAccount(sentFolderId = 10)
    private val secondAccount = createAccount(sentFolderId = 20)
    private val folderSynchronizer = FakeFolderSynchronizer()

    private val testSubject = UnifiedFolderSynchronizer(
        accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount)),
        outboxFolderManager = FakeOutboxFolderManager(),
        folderSynchronizer = folderSynchronizer,
    )

    @Test
    fun `should synchronize each account's folder with the role and send its pending messages`() {
        testSubject.synchronize(FolderRole.SENT, listener = null)

        assertThat(folderSynchronizer.synchronizedFolders).containsExactly(
            firstAccount.id to LegacyFolderIdFactory.of(10),
            secondAccount.id to LegacyFolderIdFactory.of(20),
        )
        assertThat(folderSynchronizer.sentPendingMessages).containsExactly(firstAccount.id, secondAccount.id)
    }

    private fun createAccount(sentFolderId: Long): LegacyAccount =
        FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = sentFolderId)
}
