package app.smallthings.email.legacy.mailstore

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.uuid.ExperimentalUuidApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import app.smallthings.email.app.common.account.data.AccountLocalDataSource
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.app.common.account.data.LegacyInMemoryAccountCache
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager as SharedFakeLegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Protocols
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalUuidApi::class, ExperimentalCoroutinesApi::class)
class DefaultSpecialFolderUpdaterTest {
    private val accountId = AccountIdFactory.create()
    private val account = createAccount(accountId)
    private val accountManager = FakeLegacyAccountManager(initialAccounts = listOf(account))
    private val remoteFolderQueryRepository = FakeRemoteFolderQueryRepository()
    private val folderDetailsRepository = FakeFolderDetailsRepository()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val testDispatcher = UnconfinedTestDispatcher()
    private val coroutineScope = CoroutineScope(testDispatcher)

    private val subject = DefaultSpecialFolderUpdater(
        accountManager = accountManager,
        remoteFolderQueryRepository = remoteFolderQueryRepository,
        folderDetailsRepository = folderDetailsRepository,
        accountId = accountId,
        coroutineScope = coroutineScope,
        logger = TestLogger(),
        ioDispatcher = testDispatcher,
    )

    @Test
    fun `awaited archive selection waits for visibility and sets the requested pair on the latest account`() =
        runTest(testDispatcher) {
            val archive = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
            remoteFolderQueryRepository.remoteFolders = listOf(archive)
            accountManager.updateSync(accountId) {
                it.copy(archiveFolderId = archive.id, archiveFolderSelection = SpecialFolderSelection.MANUAL)
            }
            val release = CompletableDeferred<Unit>()
            folderDetailsRepository.onPartialUpdate = {
                release.await()
                Outcome.success(Unit)
            }

            val save = async {
                subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
            }
            try {
                runCurrent()
                assertThat(folderDetailsRepository.partialUpdates)
                    .containsExactly(PartialUpdatableFolderDetails(folderId = archive.id, visible = true))
                assertThat(save.isCompleted).isEqualTo(false)
                accountManager.updateSync(accountId) {
                    it.copy(
                        archiveFolderId = 6L,
                        archiveFolderSelection = SpecialFolderSelection.AUTOMATIC,
                        draftsFolderId = 8L,
                        draftsFolderSelection = SpecialFolderSelection.MANUAL,
                    )
                }
            } finally {
                release.complete(Unit)
            }
            save.await()

            val saved = checkNotNull(accountManager.findById(accountId))
            assertThat(saved.archiveFolderId).isEqualTo(archive.id)
            assertThat(saved.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
            assertThat(saved.draftsFolderId).isEqualTo(8L)
            assertThat(saved.draftsFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        }

    @Test
    fun `awaited archive selection reports account removal during visibility with the same pair`() =
        runTest(testDispatcher) {
            val archive = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
            remoteFolderQueryRepository.remoteFolders = listOf(archive)
            accountManager.updateSync(accountId) {
                it.copy(archiveFolderId = archive.id, archiveFolderSelection = SpecialFolderSelection.MANUAL)
            }
            folderDetailsRepository.onPartialUpdate = {
                accountManager.remove(accountId)
                Outcome.success(Unit)
            }

            val result = runCatching {
                subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
            }

            assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf<LegacyAccountNotFoundException>()
            assertThat(accountManager.findById(accountId)).isNull()
        }

    @Test
    fun `retired archive selection stops before visibility and assignment`() = runTest(testDispatcher) {
        val archive = createRemoteFolder(5, FolderType.ARCHIVE, "Archive")
        remoteFolderQueryRepository.remoteFolders = listOf(archive)
        val storage = mock<AccountLocalDataSource>()
        val existing = account.copy(accountNumber = 0)
        val restored = existing.copy()
        whenever(storage.loadAll()).thenReturn(listOf(existing))
        whenever(storage.getById(accountId)).thenReturn(restored)
        val manager = DefaultLegacyAccountManager(storage, LegacyInMemoryAccountCache(), mock(), testDispatcher)
        val updater = DefaultSpecialFolderUpdater(
            manager, remoteFolderQueryRepository, folderDetailsRepository,
            accountId, coroutineScope, TestLogger(), testDispatcher,
        )
        val original = checkNotNull(manager.bindAccount(accountId))
        val read = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        remoteFolderQueryRepository.onGetAll = {
            read.complete(Unit)
            release.await()
        }
        val save = async {
            runCatching { updater.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL) }
        }
        try {
            read.await()
            assertThat(save.isCompleted).isEqualTo(false)
            manager.delete(accountId)
            manager.publishImportedAccount(restored, emptyMap())
            remoteFolderQueryRepository.remoteFolders = listOf(createRemoteFolder(5, FolderType.REGULAR, "Restored"))
            assertThat(original.isCurrent()).isEqualTo(false)
        } finally {
            release.complete(Unit)
        }
        assertThat(save.await().exceptionOrNull()).isNotNull().isInstanceOf<LegacyAccountNotFoundException>()
        assertThat(folderDetailsRepository.partialUpdates.size).isEqualTo(0)
        assertThat(manager.findById(accountId)).isEqualTo(restored)
        verify(storage, times(1)).save(any(), any())
    }

    @Test
    fun `awaited archive selection checks visibility when the manual selection already matches`() =
        runTest(testDispatcher) {
            val archive = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
            remoteFolderQueryRepository.remoteFolders = listOf(archive)
            subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
            folderDetailsRepository.partialUpdates.clear()
            folderDetailsRepository.onPartialUpdate = { Outcome.failure(FolderError.Unavailable) }

            val result = runCatching {
                subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
            }

            assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf<MessagingException>()
            assertThat(folderDetailsRepository.partialUpdates)
                .containsExactly(PartialUpdatableFolderDetails(folderId = archive.id, visible = true))
        }

    @Test
    fun `awaited archive selection rejects a removed folder before writing`() = runTest(testDispatcher) {
        val result = runCatching {
            subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, 5L, SpecialFolderSelection.MANUAL)
        }

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf<MessagingException>()
        assertThat(folderDetailsRepository.partialUpdates.size).isEqualTo(0)
        assertThat(checkNotNull(accountManager.findById(accountId)).archiveFolderId).isNull()
    }

    @Test
    fun `awaited archive selection propagates an account writer failure and retries`() = runTest(testDispatcher) {
        val archive = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
        remoteFolderQueryRepository.remoteFolders = listOf(archive)
        val writeFailure = IllegalStateException("Synthetic account write failed")
        accountManager.beforeUpdateSync = { throw writeFailure }

        val result = runCatching {
            subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
        }

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf<IllegalStateException>()
            .hasMessage(writeFailure.message)
        assertThat(checkNotNull(accountManager.findById(accountId)).archiveFolderId).isNull()
        accountManager.beforeUpdateSync = {}
        subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, archive.id, SpecialFolderSelection.MANUAL)
        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(archive.id)
        assertThat(saved.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
    }

    @Test
    fun `updateSpecialFoldersSync should update all folders synchronously`() = runTest {
        // Arrange
        val inboxFolder = createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX")
        val draftsFolder = createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts")
        val sentFolder = createRemoteFolder(id = 3, type = FolderType.SENT, serverId = "Sent")
        val trashFolder = createRemoteFolder(id = 4, type = FolderType.TRASH, serverId = "Trash")
        val archiveFolder = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
        val spamFolder = createRemoteFolder(id = 6, type = FolderType.SPAM, serverId = "Spam")

        remoteFolderQueryRepository.remoteFolders =
            listOf(inboxFolder, draftsFolder, sentFolder, trashFolder, archiveFolder, spamFolder)

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.inboxFolderId).isEqualTo(1L)
        assertThat(updatedAccount.draftsFolderId).isEqualTo(2L)
        assertThat(updatedAccount.sentFolderId).isEqualTo(3L)
        assertThat(updatedAccount.trashFolderId).isEqualTo(4L)
        assertThat(updatedAccount.archiveFolderId).isEqualTo(5L)
        assertThat(updatedAccount.spamFolderId).isEqualTo(6L)
    }

    @Test
    fun `updateSpecialFolders should update all folders asynchronously`() = runTest {
        // Arrange
        val inboxFolder = createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX")
        val draftsFolder = createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts")
        remoteFolderQueryRepository.remoteFolders = listOf(inboxFolder, draftsFolder)

        // Act
        subject.updateSpecialFolders()
        testDispatcher.scheduler.advanceUntilIdle()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.inboxFolderId).isEqualTo(1L)
        assertThat(updatedAccount.draftsFolderId).isEqualTo(2L)
    }

    @Test
    fun `updateSpecialFoldersSync should update imported folders by server ID`() = runTest {
        // Arrange
        val accountWithImports = account.copy(
            importedDraftsFolder = "ImportedDrafts",
            draftsFolderSelection = SpecialFolderSelection.MANUAL,
        )
        accountManager.updateSync(accountId) { accountWithImports }

        val draftsFolder = createRemoteFolder(id = 10, type = FolderType.REGULAR, serverId = "ImportedDrafts")
        remoteFolderQueryRepository.remoteFolders = listOf(draftsFolder)

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.draftsFolderId).isEqualTo(10L)
        assertThat(updatedAccount.importedDraftsFolder).isNull()
    }

    @Test
    fun `choosing a replacement archive before refresh supersedes its imported server ID`() = runTest {
        val imported = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
        val chosen = createRemoteFolder(id = 6, type = FolderType.REGULAR, serverId = "Records")
        remoteFolderQueryRepository.remoteFolders = listOf(imported, chosen)
        accountManager.updateSync(accountId) {
            it.copy(importedArchiveFolder = imported.serverId, archiveFolderSelection = SpecialFolderSelection.MANUAL)
        }

        subject.setSpecialFolderAndAwait(FolderType.ARCHIVE, chosen.id, SpecialFolderSelection.MANUAL)
        subject.updateSpecialFoldersSync()

        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(chosen.id)
        assertThat(saved.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(saved.importedArchiveFolder).isNull()
    }

    @Test
    fun `explicit no trash during refresh supersedes a pending manual import even when local ID is already null`() =
        runTest {
            val trash = createRemoteFolder(id = 2, type = FolderType.TRASH, serverId = "Deleted Items")
            val sent = createRemoteFolder(id = 3, type = FolderType.SENT, serverId = "Sent Items")
            remoteFolderQueryRepository.remoteFolders = listOf(trash, sent)
            accountManager.updateSync(accountId) {
                it.copy(importedTrashFolder = trash.serverId, trashFolderSelection = SpecialFolderSelection.MANUAL)
            }
            remoteFolderQueryRepository.onGetAll = {
                subject.setSpecialFolderAndAwait(FolderType.TRASH, null, SpecialFolderSelection.MANUAL)
            }

            subject.updateSpecialFoldersSync()

            val saved = checkNotNull(accountManager.findById(accountId))
            assertThat(saved.trashFolderId).isNull()
            assertThat(saved.trashFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
            assertThat(saved.importedTrashFolder).isNull()
            assertThat(saved.sentFolderId).isEqualTo(sent.id)
        }

    @Test
    fun `explicit none and an existing custom trash folder survive refresh with a provider default`() = runTest {
        val providerTrash = createRemoteFolder(id = 2, type = FolderType.TRASH, serverId = "Deleted Items")
        val custom = createRemoteFolder(id = 3, type = FolderType.REGULAR, serverId = "Recovery")
        remoteFolderQueryRepository.remoteFolders = listOf(providerTrash, custom)
        for (selection in listOf(null, custom.id)) {
            accountManager.updateSync(accountId) { it.copy(trashFolderId = selection, trashFolderSelection = SpecialFolderSelection.MANUAL) }
            subject.updateSpecialFoldersSync()
            val saved = checkNotNull(accountManager.findById(accountId))
            assertThat(saved.trashFolderId).isEqualTo(selection)
            assertThat(saved.trashFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        }
    }

    @Test
    fun `automatic trash cannot take a mailbox manually selected for archiving`() = runTest {
        val folder = createRemoteFolder(id = 2, type = FolderType.TRASH, serverId = "Deleted Items")
        remoteFolderQueryRepository.remoteFolders = listOf(folder)
        accountManager.updateSync(accountId) {
            it.copy(archiveFolderId = folder.id, archiveFolderSelection = SpecialFolderSelection.MANUAL,
                trashFolderSelection = SpecialFolderSelection.AUTOMATIC)
        }
        subject.updateSpecialFoldersSync()
        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(folder.id)
        assertThat(saved.trashFolderId).isNull()
    }

    @Test
    fun `manual archive chosen during catalog lookup takes precedence over existing automatic trash`() = runTest {
        val first = createRemoteFolder(2, FolderType.TRASH, "Deleted Items")
        val second = createRemoteFolder(3, FolderType.TRASH, "Other trash")
        remoteFolderQueryRepository.remoteFolders = listOf(first, second)
        accountManager.updateSync(accountId) { it.copy(trashFolderId = first.id) }
        remoteFolderQueryRepository.onGetAll = {
            accountManager.updateSync(accountId) { it.copy(archiveFolderSelection = SpecialFolderSelection.MANUAL, archiveFolderId = first.id) }
        }

        subject.updateSpecialFoldersSync()

        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(first.id)
        assertThat(saved.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(saved.trashFolderId).isEqualTo(second.id)
        assertThat(saved.trashFolderSelection).isEqualTo(SpecialFolderSelection.AUTOMATIC)
        assertThat(folderDetailsRepository.partialUpdates).containsExactly(
            PartialUpdatableFolderDetails(folderId = second.id, visible = true),
        )
    }

    @Test
    fun `manual reservation made during visibility causes a fresh plan before publishing`() = runTest {
        val first = createRemoteFolder(2, FolderType.TRASH, "Deleted Items")
        val second = createRemoteFolder(3, FolderType.TRASH, "Other trash")
        remoteFolderQueryRepository.remoteFolders = listOf(first, second)
        folderDetailsRepository.onPartialUpdate = {
            folderDetailsRepository.onPartialUpdate = { Outcome.success(Unit) }
            accountManager.updateSync(accountId) {
                it.copy(archiveFolderSelection = SpecialFolderSelection.MANUAL, archiveFolderId = first.id)
            }
            Outcome.success(Unit)
        }

        subject.updateSpecialFoldersSync()

        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(first.id)
        assertThat(saved.trashFolderId).isEqualTo(second.id)
        assertThat(folderDetailsRepository.partialUpdates).containsExactly(
            PartialUpdatableFolderDetails(folderId = first.id, visible = true),
            PartialUpdatableFolderDetails(folderId = second.id, visible = true),
        )
    }

    @Test
    fun `pending import received during lookup keeps its local and server IDs reserved`() = pendingImportDuringLookup(null)

    @Test
    fun `pending import received during lookup preserves another manual assignment to its old folder`() = pendingImportDuringLookup(2L)

    private fun pendingImportDuringLookup(draftsId: Long?) = runTest {
        val first = createRemoteFolder(2, FolderType.TRASH, "Deleted Items")
        val second = createRemoteFolder(3, FolderType.TRASH, "Other trash")
        remoteFolderQueryRepository.remoteFolders = listOf(first, second)
        accountManager.updateSync(accountId) {
            it.copy(draftsFolderId = draftsId, draftsFolderSelection = SpecialFolderSelection.MANUAL,
                importedSentFolder = second.serverId)
        }
        remoteFolderQueryRepository.onGetAll = {
            accountManager.updateSync(accountId) {
                it.copy(archiveFolderSelection = SpecialFolderSelection.MANUAL,
                    archiveFolderId = first.id, importedArchiveFolder = second.serverId)
            }
        }

        subject.updateSpecialFoldersSync()

        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(first.id)
        assertThat(saved.importedArchiveFolder).isEqualTo(second.serverId)
        assertThat(saved.draftsFolderId).isEqualTo(draftsId)
        assertThat(saved.draftsFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(saved.sentFolderId).isNull()
        assertThat(saved.trashFolderId).isNull()
        assertThat(folderDetailsRepository.partialUpdates.size).isEqualTo(0)
    }

    @Test
    fun `automatic archive respects imported manual trash before its local ID is resolved`() = runTest {
        val folder = createRemoteFolder(id = 2, type = FolderType.ARCHIVE, serverId = "Archive")
        remoteFolderQueryRepository.remoteFolders = listOf(folder)
        accountManager.updateSync(accountId) {
            it.copy(archiveFolderSelection = SpecialFolderSelection.AUTOMATIC, importedArchiveFolder = folder.serverId,
                importedTrashFolder = folder.serverId, trashFolderId = null,
                trashFolderSelection = SpecialFolderSelection.MANUAL)
        }
        subject.updateSpecialFoldersSync()
        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isNull()
        assertThat(saved.trashFolderId).isEqualTo(folder.id)
        assertThat(saved.trashFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(saved.importedTrashFolder).isNull()
    }

    @Test
    fun `updateSpecialFoldersSync should fallback to automatic selection if manual folder missing`() = runTest {
        // Arrange
        val accountWithManual = account.copy(
            draftsFolderId = 99L,
            draftsFolderSelection = SpecialFolderSelection.MANUAL,
        )
        accountManager.updateSync(accountId) { accountWithManual }

        // Remote folders do NOT include ID 99, but has a folder named "Drafts"
        val draftsFolder = createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts")
        remoteFolderQueryRepository.remoteFolders = listOf(draftsFolder)

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.draftsFolderId).isEqualTo(2L)
        assertThat(updatedAccount.draftsFolderSelection).isEqualTo(SpecialFolderSelection.AUTOMATIC)
    }

    @Test
    fun `updateSpecialFoldersSync for POP3 should only update Inbox`() = runTest {
        // Arrange
        val pop3Account = account.copy(
            incomingServerSettings = account.incomingServerSettings.copy(type = Protocols.POP3),
        )
        accountManager.updateSync(accountId) { pop3Account }

        val inboxFolder = createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX")
        val draftsFolder = createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts")
        remoteFolderQueryRepository.remoteFolders = listOf(inboxFolder, draftsFolder)

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.inboxFolderId).isEqualTo(1L)
        assertThat(updatedAccount.draftsFolderId).isNull()
    }

    @Test
    fun `updateSpecialFoldersSync should keep account changes made while folders are queried`() = runTest {
        // Arrange
        remoteFolderQueryRepository.remoteFolders = listOf(
            createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX"),
            createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts"),
        )
        remoteFolderQueryRepository.onGetAll = {
            // Simulates another component saving the account, e.g. a refreshed OAuth state
            accountManager.updateSync(accountId) { it.copy(oAuthState = "refreshed") }
        }

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.oAuthState).isEqualTo("refreshed")
        assertThat(updatedAccount.inboxFolderId).isEqualTo(1L)
        assertThat(updatedAccount.draftsFolderId).isEqualTo(2L)
    }

    @Test
    fun `setting the automatically detected archive folder makes the same folder manual`() = runTest {
        val archiveFolder = createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive")
        remoteFolderQueryRepository.remoteFolders = listOf(archiveFolder)
        subject.updateSpecialFoldersSync()
        val detected = checkNotNull(accountManager.findById(accountId))
        assertThat(detected.archiveFolderId).isEqualTo(archiveFolder.id)
        assertThat(detected.archiveFolderSelection).isEqualTo(SpecialFolderSelection.AUTOMATIC)

        subject.setSpecialFolder(FolderType.ARCHIVE, archiveFolder.id, SpecialFolderSelection.MANUAL)
        testDispatcher.scheduler.advanceUntilIdle()

        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.archiveFolderId).isEqualTo(archiveFolder.id)
        assertThat(saved.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
    }

    @Test
    fun `setSpecialFolder should keep another special folder chosen in the meantime`() = runTest {
        // Arrange
        remoteFolderQueryRepository.remoteFolders = emptyList()
        accountManager.onFindById = {
            // Simulates another special folder being chosen after this update read the account
            accountManager.onFindById = {}
            accountManager.updateSync(accountId) {
                it.copy(
                    draftsFolderId = 20L,
                    draftsFolderSelection = SpecialFolderSelection.MANUAL,
                )
            }
        }

        // Act
        subject.setSpecialFolder(FolderType.ARCHIVE, 10L, SpecialFolderSelection.MANUAL)

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.archiveFolderId).isEqualTo(10L)
        assertThat(updatedAccount.draftsFolderId).isEqualTo(20L)
        assertThat(updatedAccount.draftsFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
    }

    @Test
    fun `updateSpecialFoldersSync should keep a special folder chosen while folders are queried`() = runTest {
        // Arrange
        remoteFolderQueryRepository.remoteFolders = listOf(
            createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX"),
            createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts"),
            createRemoteFolder(id = 5, type = FolderType.REGULAR, serverId = "MyArchive"),
        )
        remoteFolderQueryRepository.onGetAll = {
            // Simulates the user choosing an archive folder while the special folders are being updated
            accountManager.updateSync(accountId) {
                it.copy(
                    archiveFolderId = 5L,
                    archiveFolderSelection = SpecialFolderSelection.MANUAL,
                )
            }
        }

        // Act
        subject.updateSpecialFoldersSync()

        // Assert
        val updatedAccount = accountManager.findById(accountId)!!
        assertThat(updatedAccount.archiveFolderId).isEqualTo(5L)
        assertThat(updatedAccount.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(updatedAccount.draftsFolderId).isEqualTo(2L)
    }

    @Test
    fun `automatic archive result should keep a different manual choice made during the query`() = runTest {
        remoteFolderQueryRepository.remoteFolders = listOf(
            createRemoteFolder(id = 2, type = FolderType.DRAFTS, serverId = "Drafts"),
            createRemoteFolder(id = 5, type = FolderType.ARCHIVE, serverId = "Archive"),
            createRemoteFolder(id = 7, type = FolderType.REGULAR, serverId = "MyArchive"),
        )
        remoteFolderQueryRepository.onGetAll = {
            accountManager.updateSync(accountId) { current ->
                current.copy(archiveFolderId = 7L, archiveFolderSelection = SpecialFolderSelection.MANUAL)
            }
        }

        subject.updateSpecialFoldersSync()

        val updated = checkNotNull(accountManager.findById(accountId))
        assertThat(updated.archiveFolderId).isEqualTo(7L)
        assertThat(updated.archiveFolderSelection).isEqualTo(SpecialFolderSelection.MANUAL)
        assertThat(updated.draftsFolderId).isEqualTo(2L)
        assertThat(updated.draftsFolderSelection).isEqualTo(SpecialFolderSelection.AUTOMATIC)
    }

    @Test
    fun `updateSpecialFoldersSync should show and sync a new inbox without touching the unified inbox setting`() =
        runTest {
            // Arrange
            accountManager.updateSync(accountId) { it.copy(inboxFolderId = 7L) }
            remoteFolderQueryRepository.remoteFolders = listOf(
                createRemoteFolder(id = 7, type = FolderType.REGULAR, serverId = "OldInbox"),
                createRemoteFolder(id = 1, type = FolderType.INBOX, serverId = "INBOX"),
            )

            // Act
            subject.updateSpecialFoldersSync()

            // Assert
            assertThat(folderDetailsRepository.partialUpdates).containsExactly(
                PartialUpdatableFolderDetails(
                    folderId = 1L,
                    visible = true,
                    syncEnabled = true,
                    notificationsEnabled = true,
                ),
            )
        }

    @Test
    fun `a failed visibility write stops later effects and blocks the entire account publication until retry`() = runTest {
        remoteFolderQueryRepository.remoteFolders = listOf(
            createRemoteFolder(1, FolderType.INBOX, "INBOX"),
            createRemoteFolder(5, FolderType.ARCHIVE, "Archive"),
            createRemoteFolder(6, FolderType.DRAFTS, "Drafts"),
        )
        folderDetailsRepository.onPartialUpdate = {
            if (folderDetailsRepository.partialUpdates.size == 2) Outcome.failure(FolderError.Unavailable)
            else Outcome.success(Unit)
        }
        val failure = runCatching { subject.updateSpecialFoldersSync() }
        assertThat(failure.exceptionOrNull()).isNotNull().isInstanceOf<MessagingException>()
        assertThat(accountManager.findById(accountId)).isEqualTo(account)
        assertThat(folderDetailsRepository.partialUpdates.map { it.folderId }).containsExactly(1L, 5L)

        subject.updateSpecialFoldersSync()
        assertThat(folderDetailsRepository.partialUpdates.map { it.folderId }).containsExactly(1L, 5L, 1L, 5L, 6L)
        val saved = checkNotNull(accountManager.findById(accountId))
        assertThat(saved.inboxFolderId).isEqualTo(1L)
        assertThat(saved.archiveFolderId).isEqualTo(5L)
        assertThat(saved.draftsFolderId).isEqualTo(6L)
    }

    @Test
    fun `async direct choice and automatic refresh do not publish invisible folders`() = runTest {
        folderDetailsRepository.onPartialUpdate = { Outcome.failure(FolderError.Unavailable) }
        remoteFolderQueryRepository.remoteFolders = listOf(createRemoteFolder(1, FolderType.INBOX, "INBOX"))
        subject.setSpecialFolder(FolderType.ARCHIVE, 5L, SpecialFolderSelection.MANUAL)
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(accountManager.findById(accountId)).isEqualTo(account)
        subject.updateSpecialFolders()
        testDispatcher.scheduler.advanceUntilIdle()
        assertThat(folderDetailsRepository.partialUpdates.map { it.folderId }).containsExactly(5L, 1L)
        assertThat(accountManager.findById(accountId)).isEqualTo(account)
    }

    @Test
    fun `folder refresh begun before account replacement cannot update the replacement`() = runTest(testDispatcher) {
        val finish = subject.beginFolderRefresh()
        val replacement = account.copy(name = "replacement")
        accountManager.remove(accountId)
        accountManager.replace(replacement)
        remoteFolderQueryRepository.onGetAll = { error("must not query replacement") }
        finish()
        assertThat(accountManager.findById(accountId)).isEqualTo(replacement)
    }

    private fun createAccount(id: AccountId): LegacyAccount {
        val profile = ProfileDto(
            id = id,
            name = "name",
            color = 0,
            avatar = AvatarDto(
                accountId = id,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "A",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        )
        val incoming = ServerSettings(
            type = Protocols.IMAP,
            host = "example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        )
        val outgoing = ServerSettings(
            type = "smtp",
            host = "example.com",
            port = 587,
            connectionSecurity = ConnectionSecurity.STARTTLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = id,
            name = "acc",
            email = "user@example.com",
            profile = profile,
            incomingServerSettings = incoming,
            outgoingServerSettings = outgoing,
            identities = listOf(Identity(name = "n", email = "user@example.com")),
        )
    }

    private fun createRemoteFolder(id: Long, type: FolderType, serverId: String): RemoteFolder {
        return RemoteFolder(id, serverId, "Folder $serverId", type)
    }

    private class FakeRemoteFolderQueryRepository : RemoteFolderQueryRepository {
        var remoteFolders: List<RemoteFolder> = emptyList()
        var onGetAll: suspend () -> Unit = {}

        override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
            val snapshot = remoteFolders
            onGetAll()
            return Outcome.success(snapshot)
        }
    }

    private class FakeFolderDetailsRepository : FolderDetailsRepository {
        val partialUpdates = mutableListOf<PartialUpdatableFolderDetails>()
        var onPartialUpdate: suspend () -> Outcome<Unit, FolderError> = { Outcome.success(Unit) }

        override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<FolderDetails?, FolderError> =
            Outcome.success(null)

        override suspend fun update(accountId: AccountId, folderDetails: FolderDetails): Outcome<Unit, FolderError> =
            Outcome.success(Unit)

        override suspend fun update(
            accountId: AccountId,
            partialUpdate: PartialUpdatableFolderDetails,
        ): Outcome<Unit, FolderError> {
            partialUpdates += partialUpdate
            return onPartialUpdate()
        }
    }

    private class FakeLegacyAccountManager(
        initialAccounts: List<LegacyAccount>,
    ) : SharedFakeLegacyAccountManager(initialAccounts) {
        var onFindById: () -> Unit = {}
        var beforeUpdateSync: () -> Unit = {}

        override fun findById(accountId: AccountId): LegacyAccount? = super.findById(accountId).also { onFindById() }

        override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
            beforeUpdateSync()
            return super.updateSync(accountId, transform)
        }
    }
}
