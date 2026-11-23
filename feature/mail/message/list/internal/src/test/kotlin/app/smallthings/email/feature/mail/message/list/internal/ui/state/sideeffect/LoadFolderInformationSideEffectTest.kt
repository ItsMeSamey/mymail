@file:Suppress("MaxLineLength")

package app.smallthings.email.feature.mail.message.list.internal.ui.state.sideeffect

import android.graphics.Color
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.common.state.sideeffect.StateSideEffectHandler
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeFolderQueryRepository
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeRemoteFolderQueryRepository
import app.smallthings.email.feature.mail.message.list.internal.fakes.RecordingSuspendFunction
import app.smallthings.email.feature.mail.message.list.ui.event.FolderEvent
import app.smallthings.email.feature.mail.message.list.ui.event.MessageListEvent
import app.smallthings.email.feature.mail.message.list.ui.state.Account
import app.smallthings.email.feature.mail.message.list.ui.state.Folder
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListState
import app.smallthings.email.feature.mail.folder.api.Folder as MailFolder

class LoadFolderInformationSideEffectTest : BaseSideEffectHandlerTest() {
    @Test
    fun `handle() should return Consumed when event is LoadConfigurations and folderId is set and accountIds size is one`() =
        runTest {
            // Arrange
            val accountId = AccountIdFactory.create()
            val folderId = 1L
            val folder = createMailFolder(id = folderId, name = "Inbox", isLocalOnly = true)
            val testSubject = createTestSubject(
                accountIds = setOf(accountId),
                folderId = folderId,
                folderQueryRepository = createFolderQueryRepository(
                    accountId = accountId,
                    folderId = folderId,
                    folder = folder,
                ),
            )

            // Act
            val result = testSubject.handle(
                event = MessageListEvent.LoadConfigurations,
                oldState = MessageListState.WarmingUp(),
                newState = createReadyWarmingUpState(),
            )

            // Assert
            assertThat(result).isEqualTo(StateSideEffectHandler.ConsumeResult.Consumed)
        }

    @Test
    fun `handle() should return Ignored when event is not LoadConfigurations`() = runTest {
        // Arrange
        val testSubject = createTestSubject(
            accountIds = setOf(AccountIdFactory.create()),
            folderId = 1L,
        )

        // Act
        val result = testSubject.handle(
            event = MessageListEvent.AllConfigsReady,
            oldState = MessageListState.WarmingUp(),
            newState = createReadyWarmingUpState(),
        )

        // Assert
        assertThat(result).isEqualTo(StateSideEffectHandler.ConsumeResult.Ignored)
    }

    @Test
    fun `handle() should return Consumed when folderId is null for unified folder`() = runTest {
        // Arrange
        val testSubject = createTestSubject(
            accountIds = setOf(AccountIdFactory.create()),
            folderId = null,
        )

        // Act
        val result = testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(result).isEqualTo(StateSideEffectHandler.ConsumeResult.Consumed)
    }

    @Test
    fun `handle() should dispatch unified folder when folderId is null`() = runTest {
        // Arrange
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val testSubject = createTestSubject(
            accountIds = setOf(AccountIdFactory.create()),
            folderId = null,
            dispatch = dispatch.function,
        )

        // Act
        testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(dispatch.calls).containsExactly(
            FolderEvent.FolderLoaded(
                folder = Folder(
                    id = "unified_inbox",
                    account = Account(id = UnifiedAccountId, color = Color.TRANSPARENT),
                    name = "Unified Inbox",
                    type = FolderType.INBOX,
                ),
            ),
        )
    }

    @Test
    fun `handle() should use first accountId when multiple accountIds provided`() = runTest {
        // Arrange
        val firstAccountId = AccountIdFactory.create()
        val secondAccountId = AccountIdFactory.create()
        val folderId = 1L
        val folder = createMailFolder(id = folderId, name = "Inbox", isLocalOnly = true)
        val expectedColor = Color.DKGRAY
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val testSubject = createTestSubject(
            accountIds = setOf(firstAccountId, secondAccountId),
            folderId = folderId,
            dispatch = dispatch.function,
            folderQueryRepository = createFolderQueryRepository(
                accountId = firstAccountId,
                folderId = folderId,
                folder = folder,
            ),
            profileRepository = FakeAccountProfileRepository(
                profiles = listOf(
                    createAccountProfile(accountId = firstAccountId, color = expectedColor),
                    createAccountProfile(accountId = secondAccountId),
                ),
            ),
        )

        // Act
        val result = testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(result).isEqualTo(StateSideEffectHandler.ConsumeResult.Consumed)
        assertThat(dispatch.calls).containsExactly(
            FolderEvent.FolderLoaded(
                folder = Folder(
                    id = "local_folder",
                    account = Account(id = firstAccountId, color = expectedColor),
                    name = "Inbox",
                    type = FolderType.INBOX,
                ),
            ),
        )
    }

    @Test
    fun `handle() should dispatch FolderLoaded for local only folder`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val folderId = 7L
        val folder = createMailFolder(id = folderId, name = "Local", isLocalOnly = true)
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val folderQueryRepository = createFolderQueryRepository(
            accountId = accountId,
            folderId = folderId,
            folder = folder,
        )
        val expectedColor = Color.MAGENTA
        val testSubject = createTestSubject(
            accountIds = setOf(accountId),
            folderId = folderId,
            dispatch = dispatch.function,
            folderQueryRepository = folderQueryRepository,
            profileRepository = FakeAccountProfileRepository(
                profiles = listOf(createAccountProfile(accountId = accountId, expectedColor)),
            ),
        )

        // Act
        testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(dispatch.calls).containsExactly(
            FolderEvent.FolderLoaded(
                folder = Folder(
                    id = "local_folder",
                    account = Account(id = accountId, color = expectedColor),
                    name = "Local",
                    type = FolderType.INBOX,
                ),
            ),
        )
    }

    @Test
    fun `handle() should dispatch FolderLoaded for remote folder`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val folderId = 9L
        val folder = createMailFolder(id = folderId, name = "Remote", isLocalOnly = false)
        val remoteFolder = RemoteFolder(
            id = folderId,
            serverId = "server-id",
            name = "Remote",
            type = FolderType.INBOX,
        )
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val folderQueryRepository = createFolderQueryRepository(
            accountId = accountId,
            folderId = folderId,
            folder = folder,
        )
        val remoteFolderQueryRepository = createRemoteFolderQueryRepository(
            accountId = accountId,
            remoteFolders = listOf(remoteFolder),
        )
        val expectedColor = Color.BLUE
        val testSubject = createTestSubject(
            accountIds = setOf(accountId),
            folderId = folderId,
            dispatch = dispatch.function,
            folderQueryRepository = folderQueryRepository,
            remoteFolderQueryRepository = remoteFolderQueryRepository,
            profileRepository = FakeAccountProfileRepository(
                profiles = listOf(createAccountProfile(accountId = accountId, expectedColor)),
            ),
        )

        // Act
        testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(dispatch.calls).containsExactly(
            FolderEvent.FolderLoaded(
                folder = Folder(
                    id = "server-id",
                    account = Account(id = accountId, color = expectedColor),
                    name = "Remote",
                    type = FolderType.INBOX,
                ),
            ),
        )
    }

    @Test
    fun `handle() should dispatch FolderLoaded with account color from profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val folderId = 5L
        val folder = createMailFolder(id = folderId, name = "Inbox", isLocalOnly = true)
        val expectedColor = 0xFF0000FF.toInt()
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val testSubject = createTestSubject(
            accountIds = setOf(accountId),
            folderId = folderId,
            dispatch = dispatch.function,
            folderQueryRepository = createFolderQueryRepository(
                accountId = accountId,
                folderId = folderId,
                folder = folder,
            ),
            profileRepository = FakeAccountProfileRepository(
                profiles = listOf(
                    AccountProfile(
                        id = accountId,
                        name = "Test",
                        color = expectedColor,
                        avatar = Avatar.Monogram(
                            accountId = accountId,
                            value = "T",
                        ),
                    ),
                ),
            ),
        )

        // Act
        testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(dispatch.calls).containsExactly(
            FolderEvent.FolderLoaded(
                folder = Folder(
                    id = "local_folder",
                    account = Account(id = accountId, color = expectedColor),
                    name = "Inbox",
                    type = FolderType.INBOX,
                ),
            ),
        )
    }

    @Test
    fun `handle() should not dispatch when folder is null`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val folderId = 10L
        val dispatch = RecordingSuspendFunction<MessageListEvent>()
        val folderQueryRepository = createFolderQueryRepository(
            accountId = accountId,
            folderId = folderId,
            folder = null,
        )
        val testSubject = createTestSubject(
            accountIds = setOf(accountId),
            folderId = folderId,
            dispatch = dispatch.function,
            folderQueryRepository = folderQueryRepository,
        )

        // Act
        testSubject.handle(
            event = MessageListEvent.LoadConfigurations,
            oldState = MessageListState.WarmingUp(),
            newState = MessageListState.WarmingUp(),
        )

        // Assert
        assertThat(dispatch.calls).isEmpty()
    }

    @Test
    fun `handle() should throw NoSuchElementException when remote folder data is missing for non-local folder`() =
        runTest {
            // Arrange
            val accountId = AccountIdFactory.create()
            val folderId = 11L
            val folder = createMailFolder(id = folderId, name = "Remote", isLocalOnly = false)
            val remoteFolder = RemoteFolder(
                id = 999L,
                serverId = "other",
                name = "Other",
                type = FolderType.INBOX,
            )
            val dispatch = RecordingSuspendFunction<MessageListEvent>()
            val folderQueryRepository = createFolderQueryRepository(
                accountId = accountId,
                folderId = folderId,
                folder = folder,
            )
            val remoteFolderQueryRepository = createRemoteFolderQueryRepository(
                accountId = accountId,
                remoteFolders = listOf(remoteFolder),
            )
            val expectedColor = Color.CYAN
            val testSubject = createTestSubject(
                accountIds = setOf(accountId),
                folderId = folderId,
                dispatch = dispatch.function,
                folderQueryRepository = folderQueryRepository,
                remoteFolderQueryRepository = remoteFolderQueryRepository,
                profileRepository = FakeAccountProfileRepository(
                    profiles = listOf(createAccountProfile(accountId = accountId, expectedColor)),
                ),
            )

            // Act & Assert
            assertFailure {
                testSubject.handle(
                    event = MessageListEvent.LoadConfigurations,
                    oldState = MessageListState.WarmingUp(),
                    newState = MessageListState.WarmingUp(),
                )
            }.isInstanceOf<NoSuchElementException>()
        }

    @Test
    fun `factory should create LoadFolderInformationSideEffect`() {
        // Arrange
        val factory = LoadFolderInformationSideEffect.Factory(
            accountIds = setOf(AccountIdFactory.create()),
            folderId = 1L,
            logger = TestLogger(),
            folderQueryRepository = createFolderQueryRepository(
                accountId = AccountIdFactory.create(),
                folderId = 1L,
                folder = null,
            ),
            remoteFolderQueryRepository = FakeRemoteFolderQueryRepository(),
            profileRepository = FakeAccountProfileRepository(),
        )

        // Act
        val result = factory.create(
            scope = TestScope(),
            dispatch = {},
            dispatchUiEffect = {},
        )

        // Assert
        assertThat(result).isInstanceOf(LoadFolderInformationSideEffect::class)
    }

    private fun createTestSubject(
        accountIds: Set<AccountId> = setOf(AccountIdFactory.create()),
        folderId: Long? = 1L,
        dispatch: suspend (MessageListEvent) -> Unit = {},
        logger: Logger = TestLogger(),
        folderQueryRepository: FolderQueryRepository = FakeFolderQueryRepository(),
        remoteFolderQueryRepository: RemoteFolderQueryRepository = FakeRemoteFolderQueryRepository(),
        profileRepository: AccountProfileRepository = FakeAccountProfileRepository(
            profiles = accountIds.map(::createAccountProfile),
        ),
    ) = LoadFolderInformationSideEffect(
        accountIds = accountIds,
        folderId = folderId,
        dispatch = dispatch,
        logger = logger,
        folderQueryRepository = folderQueryRepository,
        remoteFolderQueryRepository = remoteFolderQueryRepository,
        profileRepository = profileRepository,
    )

    private fun createFolderQueryRepository(
        accountId: AccountId,
        folderId: Long,
        folder: MailFolder?,
    ): FolderQueryRepository = FakeFolderQueryRepository(
        localFolders = mapOf(accountId to listOfNotNull(folder?.copy(id = folderId))),
    )

    private fun createRemoteFolderQueryRepository(
        accountId: AccountId,
        remoteFolders: List<RemoteFolder>,
    ): RemoteFolderQueryRepository = FakeRemoteFolderQueryRepository(
        remoteFolders = mapOf(accountId to remoteFolders),
    )

    private fun createMailFolder(
        id: Long,
        name: String,
        isLocalOnly: Boolean,
        type: FolderType = FolderType.INBOX,
    ) = MailFolder(
        id = id,
        name = name,
        type = type,
        isLocalOnly = isLocalOnly,
    )

    private fun createAccountProfile(accountId: AccountId, color: Int = Color.TRANSPARENT): AccountProfile =
        AccountProfile(
            id = accountId,
            name = "Test $accountId",
            color = color,
            avatar = Avatar.Monogram(
                accountId = accountId,
                value = "T",
            ),
        )

    private class FakeAccountProfileRepository(
        profiles: List<AccountProfile> = emptyList(),
    ) : AccountProfileRepository {
        private val profiles = flowOf(profiles)
        override fun getAll(): Flow<List<AccountProfile>> = profiles

        @OptIn(ExperimentalCoroutinesApi::class)
        override fun getById(id: AccountId): Flow<AccountProfile?> = profiles
            .flatMapConcat { it.asFlow() }
            .filter { it.id == id }

        override suspend fun update(accountProfile: AccountProfile) {
            error("Not implemented")
        }
    }
}
