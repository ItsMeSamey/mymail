package app.smallthings.email.compat.legacy.ui.folder

import app.cash.turbine.test
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.legacy.mailstore.FakeFolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase.GetDisplayFoldersForAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.folderIcon
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.mail.FolderType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class LiveFolderAssignmentsTest {
    @Test
    fun `home folder icons follow assigning and clearing trash while retaining localized names`() = runTest {
        val providerFolder = FakeFolderDetailsAccessor(id = 10L, name = "Éléments supprimés", type = FolderType.TRASH)
        val userFolder = FakeFolderDetailsAccessor(id = 11L, name = "À trier")
        val folders = listOf(providerFolder, userFolder)
        val account = FakeLegacyAccount.ACCOUNT.copy(trashFolderId = providerFolder.id)
        val accounts = FakeLegacyAccountManager(listOf(account))
        val store = mock<ListenableMessageStore>()
        whenever(store.getDisplayFolders<DisplayFolder>(eq(false), eq(1L), any())).thenAnswer { invocation ->
            folders.map(invocation.getArgument<FolderMapper<DisplayFolder>>(2)::map)
        }
        val stores = mock<MessageStoreManager>()
        whenever(stores.getMessageStore(account.id)).thenReturn(store)
        val repository = DefaultDisplayFolderRepository(
            accounts, mock(), stores, FakeOutboxFolderManager(1L), StandardTestDispatcher(testScheduler),
        )
        val drawer = GetDisplayFoldersForAccount(repository, mock())
        val names = FolderNameFormatter(mock())
        drawer(account.id).map { rows ->
            rows.filterIsInstance<MailDisplayFolder>().associate { names.displayName(it.folder) to folderIcon(it) }
        }.test {
            val regular = Icons.Outlined.Folder
            val trash = Icons.Outlined.Delete
            assertEquals(mapOf(providerFolder.name to trash, userFolder.name to regular), awaitItem())

            accounts.updateSync(account.id) { it.copy(isNotifySync = !it.isNotifySync) }
            testScheduler.runCurrent()
            expectNoEvents()
            verify(store).getDisplayFolders<DisplayFolder>(eq(false), eq(1L), any())

            accounts.updateSync(account.id) {
                it.copy(trashFolderId = userFolder.id, trashFolderSelection = SpecialFolderSelection.MANUAL)
            }
            assertEquals(mapOf(providerFolder.name to regular, userFolder.name to trash), awaitItem())

            accounts.updateSync(account.id) { it.copy(trashFolderId = null) }
            assertEquals(mapOf(providerFolder.name to regular, userFolder.name to regular), awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun restoredAccountWithTheSameIdUsesTheNewFolderStoreAndOutbox() = runTest {
        val account = FakeLegacyAccount.ACCOUNT
        val accounts = FakeLegacyAccountManager(listOf(account))
        val stores = mock<MessageStoreManager>()
        val outboxIds = mutableMapOf(account.id to 1L)
        val original = mock<ListenableMessageStore>()
        val replacement = mock<ListenableMessageStore>()
        fun bind(store: ListenableMessageStore, outboxId: Long, folderName: String) {
            whenever(store.getDisplayFolders<DisplayFolder>(eq(false), eq(outboxId), any())).thenAnswer { invocation ->
                val map = invocation.getArgument<FolderMapper<DisplayFolder>>(2)
                listOf(map.map(FakeFolderDetailsAccessor(id = 11L, name = folderName)))
            }
        }
        bind(original, 1L, "Original")
        bind(replacement, 2L, "Restored")
        whenever(stores.getMessageStore(account.id)).thenReturn(original)
        val repository = DefaultDisplayFolderRepository(
            accounts, mock(), stores, FakeOutboxFolderManager(outboxIdMapping = outboxIds),
            StandardTestDispatcher(testScheduler),
        )
        repository.getDisplayFoldersFlow(account.id).map { rows -> rows.map { it.folder.name } }.test {
            assertEquals(listOf("Original"), awaitItem())
            accounts.remove(account.id)
            assertEquals(emptyList(), awaitItem())
            verify(original).removeFolderSettingsChangedListener(any())

            whenever(stores.getMessageStore(account.id)).thenReturn(replacement)
            outboxIds[account.id] = 2L
            accounts.createSync(account)
            assertEquals(listOf("Restored"), awaitItem())
            verify(replacement).addFolderSettingsChangedListener(any())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
