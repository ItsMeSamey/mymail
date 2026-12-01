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

    @Test
    fun `refresh completes after both account folders and reports a partial failure`() {
        val results = mutableListOf<Boolean>()
        testSubject.synchronize(FolderRole.SENT, listener = null) { results += it }

        folderSynchronizer.completions.last()(false)
        assertThat(results).containsExactly()
        folderSynchronizer.completions.first()(true)
        assertThat(results).containsExactly(false)
    }

    @Test
    fun `refresh excludes other account folders and changed role mappings`() {
        val results = mutableListOf<Boolean>()
        val visible = mapOf(firstAccount.id to 99L, secondAccount.id to 20L)
        testSubject.synchronize(FolderRole.SENT, listener = null, visibleTargets = visible) { results += it }

        assertThat(folderSynchronizer.synchronizedFolders).containsExactly(secondAccount.id to LegacyFolderIdFactory.of(20))
        assertThat(folderSynchronizer.sentPendingMessages).containsExactly(secondAccount.id)
        folderSynchronizer.completions.single()(true)
        assertThat(results).containsExactly(true)
    }

    private fun createAccount(sentFolderId: Long): LegacyAccount =
        FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = sentFolderId)
}
