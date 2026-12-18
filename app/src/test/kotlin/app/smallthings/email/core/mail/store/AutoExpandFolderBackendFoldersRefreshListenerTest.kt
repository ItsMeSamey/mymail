package app.smallthings.email.legacy.mailstore

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.FakeLegacyAccount
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import org.junit.Test

class AutoExpandFolderBackendFoldersRefreshListenerTest {
    private val account = FakeLegacyAccount.create().copy(inboxFolderId = INBOX_FOLDER_ID)
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val folderQueryRepository = FakeFolderQueryRepository(
        folderIdsByServerId = mapOf(IMPORTED_FOLDER_SERVER_ID to IMPORTED_FOLDER_ID),
        presentFolderIds = setOf(INBOX_FOLDER_ID, IMPORTED_FOLDER_ID, USER_FOLDER_ID),
    )

    private val testSubject = AutoExpandFolderBackendFoldersRefreshListener(
        accountManager = accountManager,
        accountId = account.id,
        folderQueryRepository = folderQueryRepository,
    )

    @Test
    fun `refresh should apply the imported auto-expand folder and clear it`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(IMPORTED_FOLDER_ID)
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `later refresh should keep the auto-expand folder chosen after the import`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        refreshFolderList()
        accountManager.updateSync(account.id) { it.copy(autoExpandFolderId = USER_FOLDER_ID) }

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull()
            .prop(LegacyAccount::autoExpandFolderId).isEqualTo(USER_FOLDER_ID)
    }

    @Test
    fun `refresh should keep account changes made while folders are queried`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        folderQueryRepository.onQuery = {
            // Simulates another component saving the account, e.g. a refreshed OAuth state
            accountManager.updateSync(account.id) { it.copy(oAuthState = "refreshed") }
        }

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::oAuthState).isEqualTo("refreshed")
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(IMPORTED_FOLDER_ID)
        }
    }

    @Test
    fun `refresh should keep the auto-expand folder chosen during an imported folder lookup`() = runTest {
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        folderQueryRepository.onQuery = {
            accountManager.updateSync(account.id) {
                it.copy(autoExpandFolderId = USER_FOLDER_ID, importedAutoExpandFolder = null)
            }
        }

        refreshFolderList()

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(USER_FOLDER_ID)
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `first refresh should keep None chosen after the refresh starts`() = runTest {
        accountManager.replace(account.copy(inboxFolderId = null, importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        val finish = testSubject.onBeforeFolderListRefresh()
        accountManager.updateSync(account.id) {
            it.copy(autoExpandFolderId = null, importedAutoExpandFolder = null)
        }
        // Special folders are applied before the auto-select listener runs.
        accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }

        finish()

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::inboxFolderId).isEqualTo(INBOX_FOLDER_ID)
            prop(LegacyAccount::autoExpandFolderId).isNull()
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `overlapping refreshes retain the first-sync state of their own updater`() = runTest {
        accountManager.replace(account.copy(inboxFolderId = null, autoExpandFolderId = null))
        val first = testSubject.onBeforeFolderListRefresh()
        accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }
        val second = testSubject.onBeforeFolderListRefresh()
        first()
        second()
        assertThat(accountManager.findById(account.id)?.autoExpandFolderId).isEqualTo(INBOX_FOLDER_ID)
    }

    @Test
    fun `empty or missing import wins over first sync inbox and a present local selection`() = runTest {
        for (imported in listOf("", "missing")) {
            accountManager.replace(account.copy(
                inboxFolderId = null, autoExpandFolderId = USER_FOLDER_ID, importedAutoExpandFolder = imported,
            ))
            val finish = testSubject.onBeforeFolderListRefresh()
            accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }
            finish()
            assertThat(accountManager.findById(account.id)).isNotNull().all {
                prop(LegacyAccount::autoExpandFolderId).isNull()
                prop(LegacyAccount::importedAutoExpandFolder).isNull()
            }
        }
    }

    @Test
    fun `a lookup finishing after account replacement cannot consume its identical import`() = runTest {
        val original = account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID)
        accountManager.replace(original)
        val replacement = original.copy(name = "replacement")
        folderQueryRepository.onQuery = {
            accountManager.remove(account.id)
            accountManager.replace(replacement)
        }
        refreshFolderList()
        assertThat(accountManager.findById(account.id)).isEqualTo(replacement)
    }

    private suspend fun refreshFolderList() {
        testSubject.onBeforeFolderListRefresh().invoke()
    }

    private class FakeFolderQueryRepository(
        private val folderIdsByServerId: Map<String, Long>,
        private val presentFolderIds: Set<Long>,
    ) : FolderQueryRepository {
        var onQuery: () -> Unit = {}

        override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<Folder?, FolderError> =
            error("Not used in this test")

        override suspend fun findFolderServerIdById(
            accountId: AccountId,
            folderId: Long,
        ): Outcome<FolderServerId?, FolderError> = error("Not used in this test")

        override suspend fun findIdByServerId(
            accountId: AccountId,
            folderServerId: FolderServerId,
        ): Outcome<Long?, FolderError> {
            onQuery()
            return Outcome.success(folderIdsByServerId[folderServerId.serverId])
        }

        override suspend fun isPresent(accountId: AccountId, folderId: Long): Boolean {
            onQuery()
            return folderId in presentFolderIds
        }
    }

    private companion object {
        const val INBOX_FOLDER_ID = 1L
        const val IMPORTED_FOLDER_ID = 2L
        const val USER_FOLDER_ID = 3L
        const val IMPORTED_FOLDER_SERVER_ID = "Imported"
    }
}
