package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import app.smallthings.email.compat.legacy.message.controller.MessageCounts
import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UnifiedFolderRepository
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.FakeFeatureFlagProvider
import app.smallthings.email.legacy.UiFakeLegacyAccount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal class FakeDisplayFolderRepository(
    private val foldersFlow: Flow<List<MailDisplayFolder>>,
) : DisplayFolderRepository {
    override fun getDisplayFoldersFlow(
        accountId: AccountId,
        includeHiddenFolders: Boolean,
    ): Flow<List<MailDisplayFolder>> {
        check(!includeHiddenFolders)
        return foldersFlow
    }
}

internal class FakeUnifiedFolderRepository(
    private val displayUnifiedFolderFlows: Map<FolderRole, Flow<UnifiedDisplayFolder>> = emptyMap(),
) : UnifiedFolderRepository {
    override fun getUnifiedDisplayFolderFlow(role: FolderRole): Flow<UnifiedDisplayFolder> {
        return displayUnifiedFolderFlows.getValue(role)
    }
}

internal class GetDisplayAccountsTest {
    @Test
    fun `an empty account list emits an empty drawer`() = runTest {
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.observeAll()).thenReturn(flowOf(emptyList()))
        val getAccounts = GetDisplayAccounts(
            accountManager = accounts,
            messageCountsProvider = mock(),
            messageListRepository = mock(),
            notificationStream = mock(),
            featureFlagProvider = FakeFeatureFlagProvider(),
            avatarMapper = mock(),
        )

        assertEquals(emptyList(), getAccounts().single())
    }

    @Test
    fun unifiedInboxTracksCompletedAccountsThroughAddRemoveAndReopen() = runTest {
        val first = UiFakeLegacyAccount.create().copy(isFinishedSetup = true)
        val second = UiFakeLegacyAccount.create(id = AccountIdFactory.create()).copy(isFinishedSetup = true)
        val incomplete = UiFakeLegacyAccount.create(id = AccountIdFactory.create())
        val accounts = FakeLegacyAccountManager(listOf(incomplete))
        val counts = mock<MessageCountsProvider>()
        whenever(counts.getMessageCounts(first.id)).thenReturn(MessageCounts(2, 1))
        whenever(counts.getMessageCounts(second.id)).thenReturn(MessageCounts(3, 2))
        val getAccounts = GetDisplayAccounts(
            accountManager = accounts,
            messageCountsProvider = counts,
            messageListRepository = mock(),
            notificationStream = mock(),
            featureFlagProvider = FakeFeatureFlagProvider(),
            avatarMapper = DefaultAvatarDataMapper(),
            coroutineContext = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )

        assertEquals(emptyList(), getAccounts().first())
        accounts.replace(first)
        assertEquals(listOf(UnifiedDisplayAccount::class, MailDisplayAccount::class), getAccounts().first().map { it::class })
        accounts.replace(second)
        val combined = getAccounts().first()
        assertEquals(3, combined.size)
        assertEquals(5, combined.first().unreadMessageCount)
        accounts.remove(first.id)
        assertEquals(2, getAccounts().first().size)
        accounts.remove(second.id)
        assertEquals(emptyList(), getAccounts().first())
    }

}
