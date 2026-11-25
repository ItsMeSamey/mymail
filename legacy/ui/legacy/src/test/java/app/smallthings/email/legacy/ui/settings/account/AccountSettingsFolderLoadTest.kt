package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.legacy.mailstore.SpecialFolderSelectionStrategy
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSettingsFolderLoadTest {
    @Test
    fun `repository error stays visible until a single explicit retry loads folder choices`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val accountId = AccountIdFactory.of("11111111-1111-4111-8111-111111111111")
            val accountManager = mock<LegacyAccountManager>()
            whenever(accountManager.observeAll()).thenReturn(flowOf(emptyList()))
            val inbox = RemoteFolder(id = 1, serverId = "inbox", name = "Inbox", type = FolderType.INBOX)
            val archive = RemoteFolder(id = 2, serverId = "archive", name = "Archive", type = FolderType.ARCHIVE)
            val repository = mock<RemoteFolderQueryRepository>()
            whenever(repository.getAllByAccountId(accountId)).thenReturn(
                Outcome.Failure(FolderError.Unavailable),
                Outcome.Success(listOf(archive, inbox)),
            )
            val viewModel = AccountSettingsViewModel(
                accountManager, repository, SpecialFolderSelectionStrategy(), dispatcher,
            )

            val folders = viewModel.openFolders(accountId)
            assertThat(folders.value).isEqualTo(RemoteFolderLoadState.Loading)
            advanceUntilIdle()
            assertThat(folders.value).isEqualTo(RemoteFolderLoadState.Failed)
            advanceUntilIdle()
            verify(repository).getAllByAccountId(accountId)

            viewModel.retryFolders(accountId)
            viewModel.retryFolders(accountId)
            assertThat(folders.value).isEqualTo(RemoteFolderLoadState.Loading)
            advanceUntilIdle()
            verify(repository, times(2)).getAllByAccountId(accountId)
            val loaded = folders.value as RemoteFolderLoadState.Loaded
            assertThat(loaded.info.folders).isEqualTo(listOf(inbox, archive))
            assertThat(loaded.info.automaticSpecialFolders[FolderType.ARCHIVE]).isEqualTo(archive)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `reopening Special Folders queries the current catalog for the same account`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val accountId = AccountIdFactory.create()
            val accountManager = mock<LegacyAccountManager>()
            whenever(accountManager.observeAll()).thenReturn(flowOf(emptyList()))
            val oldArchive = RemoteFolder(id = 2, serverId = "archive", name = "Archive", type = FolderType.ARCHIVE)
            val newArchive = oldArchive.copy(id = 3, serverId = "new-archive", name = "New archive")
            val repository = mock<RemoteFolderQueryRepository>()
            whenever(repository.getAllByAccountId(accountId)).thenReturn(
                Outcome.Success(listOf(oldArchive)),
                Outcome.Success(listOf(newArchive)),
            )
            val model = AccountSettingsViewModel(accountManager, repository, SpecialFolderSelectionStrategy(), dispatcher)

            val original = model.openFolders(accountId)
            advanceUntilIdle()
            assertThat((original.value as RemoteFolderLoadState.Loaded).info.folders).isEqualTo(listOf(oldArchive))

            val reopened = model.openFolders(accountId)
            assertThat(reopened.value).isEqualTo(RemoteFolderLoadState.Loading)
            advanceUntilIdle()
            val loaded = reopened.value as RemoteFolderLoadState.Loaded
            assertThat(loaded.info.folders).isEqualTo(listOf(newArchive))
            assertThat(loaded.info.automaticSpecialFolders[FolderType.ARCHIVE]).isEqualTo(newArchive)
            verify(repository, times(2)).getAllByAccountId(accountId)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
