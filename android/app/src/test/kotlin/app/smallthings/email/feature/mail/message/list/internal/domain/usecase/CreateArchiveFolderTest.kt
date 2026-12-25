package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeBackendFolderUpdater
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeBackendStorageFactory
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccount
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccountManager
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeSpecialFolderUpdaterFactory

@OptIn(ExperimentalUuidApi::class)
@Suppress("MaxLineLength")
class CreateArchiveFolderTest {
    @Test
    fun `invoke should emit InvalidFolderName and complete flow when folderName is invalid`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = createAccountList(accountUuid = accountUuid)
        val accountManager = FakeLegacyAccountManager(accounts)
        val testSubject = createTestSubject(accountManager = accountManager)
        val folderName = ""

        // Act
        testSubject(AccountIdFactory.of(accountUuid), folderName).test {
            // Assert
            val outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                .prop("error") { it.error }
                .isInstanceOf<CreateArchiveFolderOutcome.Error.InvalidFolderName>()
                .prop("folderName") { it.folderName }
                .isEqualTo(folderName)

            assertThat(accountManager.getByIdFlowCalls).isEmpty()

            awaitComplete()
        }
    }

    @Test
    fun `invoke should emit AccountNotFound and complete flow when no account uuid matches with account list`() =
        runTest {
            // Arrange
            val accountUuid = Uuid.random().toHexString()
            val accounts = createAccountList()
            val accountManager = FakeLegacyAccountManager(accounts)
            val testSubject = createTestSubject(accountManager = accountManager)
            val folderName = "TheFolder"

            // Act
            testSubject(AccountIdFactory.of(accountUuid), folderName).test {
                // Assert
                val outcome = awaitItem()
                assertThat(outcome)
                    .isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                    .prop("error") { it.error }
                    .isEqualTo(CreateArchiveFolderOutcome.Error.AccountNotFound)

                assertThat(accountManager.getByIdFlowCalls).containsExactly(AccountIdFactory.of(accountUuid))
                awaitComplete()
            }
        }

    @Test
    fun `invoke should emit UnhandledError and complete flow when BackendStorage createFolder throws MessagingException`() =
        runTest {
            // Arrange
            val accountUuid = Uuid.random().toHexString()
            val accounts = createAccountList(accountUuid)
            val exception = MessagingException("this is an error")
            val backendFolderUpdater = FakeBackendFolderUpdater(exception)
            val remoteFolderCreatorFactory = FakeRemoteFolderCreatorFactory(outcome = null)
            val testSubject = createTestSubject(
                accounts = accounts,
                backendStorageFactory = FakeBackendStorageFactory(backendFolderUpdater),
                remoteFolderCreatorFactory = remoteFolderCreatorFactory,
            )
            val folderName = "TheFolder"

            // Act
            testSubject(AccountIdFactory.of(accountUuid), folderName).test {
                // Assert
                val outcome = awaitItem()
                assertThat(outcome)
                    .isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                    .prop("error") { it.error }
                    .isInstanceOf<CreateArchiveFolderOutcome.Error.UnhandledError>()
                    .prop("throwable") { it.throwable }
                    .hasMessage(exception.message)

                assertThat(remoteFolderCreatorFactory.createCalls).isEmpty()

                awaitComplete()
            }
        }

    @Test
    fun `invoke should emit LocalFolderCreationError and complete flow when BackendStorage createFolder returns null`() =
        runTest {
            // Arrange
            val accountUuid = Uuid.random().toHexString()
            val accounts = createAccountList(accountUuid)
            val backendStorageFactory = FakeBackendStorageFactory(
                FakeBackendFolderUpdater(
                    returnEmptySetWhenCreatingFolders = true,
                ),
            )
            val remoteFolderCreatorFactory = FakeRemoteFolderCreatorFactory(outcome = null)
            val testSubject = createTestSubject(
                accounts = accounts,
                backendStorageFactory = backendStorageFactory,
            )
            val folderName = "TheFolder"

            // Act
            testSubject(AccountIdFactory.of(accountUuid), folderName).test {
                // Assert
                val outcome = awaitItem()
                assertThat(outcome)
                    .isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                    .prop("error") { it.error }
                    .isInstanceOf<CreateArchiveFolderOutcome.Error.LocalFolderCreationError>()
                    .prop("folderName") { it.folderName }
                    .isEqualTo(folderName)

                assertThat(backendStorageFactory.backendFolderUpdater.createFoldersCalls)
                    .containsExactly(createExpectedFolderInfo(folderName))
                assertThat(remoteFolderCreatorFactory.createCalls).isEmpty()
                awaitComplete()
            }
        }

    @Test
    fun `invoke should emit LocalFolderCreated when BackendStorage createFolder returns folderId`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = createAccountList(accountUuid = accountUuid)
        val backendStorageFactory = FakeBackendStorageFactory(
            FakeBackendFolderUpdater(),
        )
        val testSubject = createTestSubject(
            accounts = accounts,
            remoteFolderCreatorOutcome = Outcome.success(RemoteFolderCreationOutcome.Success.Created),
            backendStorageFactory = backendStorageFactory,
        )
        val folderName = "TheFolder"

        // Act
        testSubject(AccountIdFactory.of(accountUuid), folderName).test {
            // Assert
            val outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<CreateArchiveFolderOutcome.Success>>()
                .prop("data") { it.data }
                .isEqualTo(CreateArchiveFolderOutcome.Success.LocalFolderCreated)

            assertThat(backendStorageFactory.backendFolderUpdater.createFoldersCalls)
                .containsExactly(createExpectedFolderInfo(folderName))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `invoke should emit SyncStarted when local folder synchronization with remote starts`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = createAccountList(accountUuid)
        val backendStorageFactory = FakeBackendStorageFactory(
            FakeBackendFolderUpdater(),
        )
        val testSubject = createTestSubject(
            accounts = accounts,
            remoteFolderCreatorOutcome = Outcome.success(RemoteFolderCreationOutcome.Success.Created),
            backendStorageFactory = backendStorageFactory,
        )
        val folderName = "TheFolder"

        // Act
        testSubject(AccountIdFactory.of(accountUuid), folderName).test {
            // Assert
            skipItems(count = 1) // Skip LocalFolderCreated event.
            val outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<CreateArchiveFolderOutcome.Success>>()
                .prop("data") { it.data }
                .isInstanceOf<CreateArchiveFolderOutcome.Success.SyncStarted>()
                .prop("serverId") { it.serverId }
                .isEqualTo(FolderServerId(folderName))

            assertThat(backendStorageFactory.backendFolderUpdater.createFoldersCalls)
                .containsExactly(createExpectedFolderInfo(folderName))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `invoke should emit SyncError when remote folder creation fails for any reason`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = createAccountList(accountUuid)
        val backendStorageFactory = FakeBackendStorageFactory(
            FakeBackendFolderUpdater(),
        )
        val error = RemoteFolderCreationOutcome.Error.AlreadyExists
        val testSubject = createTestSubject(
            accounts = accounts,
            remoteFolderCreatorOutcome = Outcome.failure(error),
            backendStorageFactory = backendStorageFactory,
        )
        val folderName = "TheFolder"

        // Act
        testSubject(AccountIdFactory.of(accountUuid), folderName).test {
            // Assert
            skipItems(count = 2) // Skip LocalFolderCreated and SyncStarted event.
            val outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                .prop("error") { it.error }
                .isInstanceOf<CreateArchiveFolderOutcome.Error.SyncError.Failed>()
                .isEqualTo(
                    CreateArchiveFolderOutcome.Error.SyncError.Failed(
                        serverId = FolderServerId(folderName),
                        message = error.toString(),
                        exception = null,
                    ),
                )

            assertThat(backendStorageFactory.backendFolderUpdater.createFoldersCalls)
                .containsExactly(createExpectedFolderInfo(folderName))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `invoke should emit Success when local and remote folder creation succeed`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = createAccountList(accountUuid)
        val accountManager = FakeLegacyAccountManager(accounts)
        val backendStorageFactory = FakeBackendStorageFactory(
            FakeBackendFolderUpdater(),
        )
        val specialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory()
        val remoteFolderCreatorFactory = FakeRemoteFolderCreatorFactory(
            Outcome.success(RemoteFolderCreationOutcome.Success.Created),
        )
        val testSubject = createTestSubject(
            accountManager = accountManager,
            remoteFolderCreatorFactory = remoteFolderCreatorFactory,
            backendStorageFactory = backendStorageFactory,
            specialFolderUpdaterFactory = specialFolderUpdaterFactory,
        )
        val folderName = "TheFolder"

        // Act
        testSubject(AccountIdFactory.of(accountUuid), folderName).test {
            // Assert
            skipItems(count = 2) // Skip LocalFolderCreated and SyncStarted event.
            var outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<CreateArchiveFolderOutcome.Success>>()
                .prop("data") { it.data }
                .isEqualTo(CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders)

            outcome = awaitItem()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<CreateArchiveFolderOutcome.Success>>()
                .prop("data") { it.data }
                .isEqualTo(CreateArchiveFolderOutcome.Success.Created)

            assertThat(accountManager.getByIdFlowCalls).containsExactly(AccountIdFactory.of(accountUuid))
            assertThat(backendStorageFactory.backendFolderUpdater.createFoldersCalls)
                .containsExactly(createExpectedFolderInfo(folderName))

            assertThat(remoteFolderCreatorFactory.instance.createCalls)
                .containsExactly(
                    FakeRemoteFolderCreatorFactory.CreateCall(
                        folderServerId = FolderServerId(folderName),
                        mustCreate = false,
                        folderType = FolderType.ARCHIVE,
                    ),
                )

            assertThat(specialFolderUpdaterFactory.specialFolderUpdater.setSpecialFolderCalls).isEmpty()
            assertThat(specialFolderUpdaterFactory.specialFolderUpdater.awaitedSpecialFolderCalls)
                .transform { calls -> calls.map { it.type to it.selection } }
                .containsExactly(FolderType.ARCHIVE to SpecialFolderSelection.MANUAL)

            assertThat(specialFolderUpdaterFactory.specialFolderUpdater.updateSpecialFoldersCalls).isEqualTo(1)

            // Saving the account read before the change would undo the archive folder set by the special folder updater
            assertThat(accountManager.savedAccounts).isEmpty()

            awaitComplete()
        }
    }

    @Test
    fun `failed assignment does not emit Created and explicit retry reuses committed archive`() = runTest {
        val uuid = Uuid.random().toHexString()
        val accountId = AccountIdFactory.of(uuid)
        val folders = object : FakeBackendFolderUpdater() {
            override fun existingArchiveId(serverId: String): Long? =
                if (serverId == "Archive" && createFoldersCalls.isNotEmpty()) 1L else null
        }
        val factory = FakeSpecialFolderUpdaterFactory()
        val updater = factory.specialFolderUpdater
        val subject = createTestSubject(
            accounts = createAccountList(uuid),
            backendStorageFactory = FakeBackendStorageFactory(folders),
            remoteFolderCreatorOutcome = Outcome.success(RemoteFolderCreationOutcome.Success.Created),
            specialFolderUpdaterFactory = factory,
        )
        updater.awaitSave = { throw MessagingException("visibility failure") }
        subject(accountId, "Archive").test {
            skipItems(3)
            assertThat(awaitItem()).isInstanceOf<Outcome.Failure<CreateArchiveFolderOutcome.Error>>()
                .prop("error") { it.error }.isInstanceOf<CreateArchiveFolderOutcome.Error.UnhandledError>()
            awaitComplete()
        }
        assertThat(updater.updateSpecialFoldersCalls).isEqualTo(0)
        updater.awaitSave = { throw LegacyAccountNotFoundException(accountId) }
        subject(accountId, "Archive").test {
            skipItems(3)
            assertThat(awaitItem()).isEqualTo(Outcome.failure(CreateArchiveFolderOutcome.Error.AccountNotFound))
            awaitComplete()
        }
        updater.awaitSave = {}
        subject(accountId, "Archive").test {
            skipItems(3)
            assertThat(awaitItem()).isEqualTo(Outcome.success(CreateArchiveFolderOutcome.Success.Created))
            awaitComplete()
        }
        assertThat(folders.createFoldersCalls).containsExactly(createExpectedFolderInfo("Archive"))
        assertThat(updater.awaitedSpecialFolderCalls.map { it.folderId }).containsExactly(1L, 1L, 1L)
        assertThat(updater.updateSpecialFoldersCalls).isEqualTo(1)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun createTestSubject(
        accounts: List<LegacyAccount> = emptyList(),
        accountManager: FakeLegacyAccountManager = FakeLegacyAccountManager(accounts),
        backendStorageFactory: FakeBackendStorageFactory = FakeBackendStorageFactory(),
        remoteFolderCreatorOutcome: Outcome<
            RemoteFolderCreationOutcome.Success,
            RemoteFolderCreationOutcome.Error,
            >? = null,
        remoteFolderCreatorFactory: FakeRemoteFolderCreatorFactory = FakeRemoteFolderCreatorFactory(
            outcome = remoteFolderCreatorOutcome,
        ),
        specialFolderUpdaterFactory: FakeSpecialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory(),
    ): CreateArchiveFolder =
        CreateArchiveFolder(
            accountManager = accountManager,
            backendStorageFactory = backendStorageFactory,
            remoteFolderCreatorFactory = remoteFolderCreatorFactory,
            specialFolderUpdaterFactory = specialFolderUpdaterFactory,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private fun createAccountList(
        accountUuid: String = Uuid.random().toHexString(),
        size: Int = 10,
    ) = List(size = size) {
        val id = if (it == 0) AccountIdFactory.of(accountUuid) else AccountIdFactory.create()
        FakeLegacyAccount(id = id)
    }

    private fun createExpectedFolderInfo(folderName: String) = listOf(
        FolderInfo(
            serverId = folderName,
            name = folderName,
            type = FolderType.ARCHIVE,
        ),
    )
}

private class FakeRemoteFolderCreatorFactory(
    private val outcome: Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error>?,
) : RemoteFolderCreator.Factory {
    val createCalls = mutableListOf<AccountId>()
    val instance = FakeRemoteFolderCreator()

    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        createCalls += accountId
        return instance
    }

    data class CreateCall(
        val folderServerId: FolderServerId,
        val mustCreate: Boolean,
        val folderType: FolderType,
    )

    inner class FakeRemoteFolderCreator : RemoteFolderCreator {
        val createCalls = mutableListOf<CreateCall>()

        override suspend fun create(
            folderServerId: FolderServerId,
            mustCreate: Boolean,
            folderType: FolderType,
        ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> {
            createCalls += CreateCall(
                folderServerId = folderServerId,
                mustCreate = mustCreate,
                folderType = folderType,
            )
            return outcome ?: error("Not expected to be called in this context.")
        }
    }
}
