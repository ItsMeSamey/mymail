package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import kotlin.test.assertSame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.FakeData

internal class GetDisplayFoldersForAccountTest {

    @Test
    fun `should return account folders when account id is regular`() = runTest {
        val accountId = ACCOUNT_ID
        val folderFlow = MutableStateFlow(DISPLAY_ACCOUNT_FOLDERS)
        val displayFolderRepository = FakeDisplayFolderRepository(folderFlow)
        val testSubject = GetDisplayFoldersForAccount(
            displayFolderRepository = displayFolderRepository,
            unifiedFolderRepository = FakeUnifiedFolderRepository(),
        )

        val result = testSubject(accountId).first()

        assertSame(DISPLAY_ACCOUNT_FOLDERS, result)
        assertThat(result.map { it.folderId }).isEqualTo(listOf("${accountId}_1", "${accountId}_2"))
    }

    @Test
    fun `should return all unified folders in drawer order when account id is unified`() = runTest {
        val accountId = UnifiedAccountId
        val folderFlow = MutableStateFlow(DISPLAY_ACCOUNT_FOLDERS)
        val displayFolderRepository = FakeDisplayFolderRepository(folderFlow)
        val unifiedFolderRepository = FakeUnifiedFolderRepository(createUnifiedFolderFlows())
        val testSubject = GetDisplayFoldersForAccount(
            displayFolderRepository = displayFolderRepository,
            unifiedFolderRepository = unifiedFolderRepository,
        )

        val result = testSubject(accountId).first()

        assertThat(result).isEqualTo(
            listOf(
                createUnifiedFolder(FolderRole.INBOX),
                createUnifiedFolder(FolderRole.OUTBOX),
                createUnifiedFolder(FolderRole.DRAFTS),
                createUnifiedFolder(FolderRole.SENT),
                createUnifiedFolder(FolderRole.ARCHIVE),
                createUnifiedFolder(FolderRole.SPAM),
                createUnifiedFolder(FolderRole.TRASH),
            ),
        )
    }

    @Test
    fun `should only emit new list when account folders emit new items`() = runTest {
        val accountId = ACCOUNT_ID
        val folderFlow = MutableStateFlow(DISPLAY_ACCOUNT_FOLDERS)
        val displayFolderRepository = FakeDisplayFolderRepository(folderFlow)
        val unifiedFolderFlows = createUnifiedFolderFlows()
        val unifiedFolderRepository = FakeUnifiedFolderRepository(unifiedFolderFlows)
        val testSubject = GetDisplayFoldersForAccount(
            displayFolderRepository = displayFolderRepository,
            unifiedFolderRepository = unifiedFolderRepository,
        )

        testSubject(accountId).test {
            assertThat(awaitItem()).isEqualTo(DISPLAY_ACCOUNT_FOLDERS)

            folderFlow.emit(DISPLAY_ACCOUNT_FOLDERS_2)

            assertThat(awaitItem()).isEqualTo(DISPLAY_ACCOUNT_FOLDERS_2)

            unifiedFolderFlows.getValue(FolderRole.INBOX).emit(
                createUnifiedFolder(FolderRole.INBOX, unreadMessageCount = 3),
            )
        }
    }

    @Test
    fun `should only emit new list when unified account folders emit new items`() = runTest {
        val accountId = UnifiedAccountId
        val folderFlow = MutableStateFlow(DISPLAY_ACCOUNT_FOLDERS)
        val displayFolderRepository = FakeDisplayFolderRepository(folderFlow)
        val unifiedFolderFlows = createUnifiedFolderFlows()
        val unifiedFolderRepository = FakeUnifiedFolderRepository(unifiedFolderFlows)
        val testSubject = GetDisplayFoldersForAccount(
            displayFolderRepository = displayFolderRepository,
            unifiedFolderRepository = unifiedFolderRepository,
        )
        val updatedSentFolder = createUnifiedFolder(FolderRole.SENT, unreadMessageCount = 3)

        testSubject(accountId).test {
            val initialFolders = awaitItem()

            folderFlow.emit(DISPLAY_ACCOUNT_FOLDERS_2)
            unifiedFolderFlows.getValue(FolderRole.SENT).emit(updatedSentFolder)

            assertThat(awaitItem()).isEqualTo(
                initialFolders.map { if (it.folderId == updatedSentFolder.folderId) updatedSentFolder else it },
            )
        }
    }

    private fun createUnifiedFolderFlows(): Map<FolderRole, MutableStateFlow<UnifiedDisplayFolder>> {
        return FolderRole.entries.associateWith { MutableStateFlow(createUnifiedFolder(it)) }
    }

    private fun createUnifiedFolder(
        role: FolderRole,
        unreadMessageCount: Int = 2,
    ): UnifiedDisplayFolder {
        return UnifiedDisplayFolder(
            role = role,
            unreadMessageCount = unreadMessageCount,
            starredMessageCount = 2,
        )
    }

    private companion object {
        val DISPLAY_ACCOUNT_FOLDERS = listOf(
            MailDisplayFolder(
                accountId = ACCOUNT_ID,
                folder = FakeData.FOLDER,
                unreadMessageCount = 0,
                starredMessageCount = 0,
            ),
            MailDisplayFolder(
                accountId = ACCOUNT_ID,
                folder = FakeData.FOLDER.copy(
                    id = 2,
                    name = "Folder 2",
                ),
                unreadMessageCount = 1,
                starredMessageCount = 0,
            ),
        )

        val DISPLAY_ACCOUNT_FOLDERS_2 = DISPLAY_ACCOUNT_FOLDERS + MailDisplayFolder(
            accountId = ACCOUNT_ID,
            folder = FakeData.FOLDER.copy(
                id = 3,
                name = "Folder 3",
            ),
            unreadMessageCount = 0,
            starredMessageCount = 0,
        )
    }
}
