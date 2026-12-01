package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.prop
import kotlin.random.Random
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeBackendFolderUpdater
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeBackendStorageFactory
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccount
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccountManager
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeSpecialFolderUpdater
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeSpecialFolderUpdaterFactory
import org.junit.Test
import app.smallthings.email.legacy.mail.FolderType as LegacyFolderType

@OptIn(ExperimentalUuidApi::class)
@Suppress("MaxLineLength")
class SetArchiveFolderTest {
    @Test
    fun `invoke should successfully create folder and update account when given valid input`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = listOf(FakeLegacyAccount(id = AccountIdFactory.of(accountUuid)))

        val fakeBackendStorageFactory = FakeBackendStorageFactory()
        val fakeAccountManager = FakeLegacyAccountManager(accounts)
        val fakeSpecialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory()
        val testSubject =
            createTestSubject(fakeAccountManager, fakeBackendStorageFactory, fakeSpecialFolderUpdaterFactory)
        val folder = createRemoteFolder()

        // Act
        val outcome = testSubject(AccountIdFactory.of(accountUuid), folder)

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Success<SetAccountFolderOutcome.Success>>()
            .prop(name = "data") { it.data }
            .isEqualTo(SetAccountFolderOutcome.Success)

        assertThat(fakeBackendStorageFactory.backendFolderUpdater.changeFolderCalls)
            .containsExactly(
                FakeBackendFolderUpdater.ChangeFolderCall(
                    folderServerId = folder.serverId,
                    name = folder.name,
                    type = LegacyFolderType.ARCHIVE,
                ),
            )
        assertThat(fakeBackendStorageFactory.backendFolderUpdater.closeCalls).isEqualTo(1)
        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.awaitedSpecialFolderCalls)
            .containsExactly(
                FakeSpecialFolderUpdater.SetSpecialFolderCall(
                    type = FolderType.ARCHIVE,
                    folderId = folder.id,
                    selection = SpecialFolderSelection.MANUAL,
                ),
            )
        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.setSpecialFolderCalls).isEmpty()
        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.updateSpecialFoldersCalls).isEqualTo(0)
        // Saving the account read before the change would undo the archive folder set by the special folder updater
        assertThat(fakeAccountManager.savedAccounts).isEmpty()
    }

    @Test
    fun `invoke should return AccountNotFound when account is not found`() = runTest {
        // Arrange
        val accounts = listOf<LegacyAccount>()
        val testSubject = createTestSubject(accounts)
        val accountUuid = Uuid.random().toHexString()
        val folder = createRemoteFolder()

        // Act
        val outcome = testSubject(AccountIdFactory.of(accountUuid), folder)

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Failure<SetAccountFolderOutcome.Error>>()
            .prop(name = "error") { it.error }
            .isEqualTo(SetAccountFolderOutcome.Error.AccountNotFound)
    }

    @Test
    fun `invoke should return UnhandledError when changeFolder throws MessagingException`() = runTest {
        // Arrange
        val accountUuid = Uuid.random().toHexString()
        val accounts = listOf(FakeLegacyAccount(id = AccountIdFactory.of(accountUuid)))

        val exception = MessagingException("this is an error")
        val fakeBackendStorageFactory = FakeBackendStorageFactory(
            backendFolderUpdater = FakeBackendFolderUpdater(exception = exception),
        )
        val fakeAccountManager = FakeLegacyAccountManager(accounts)
        val fakeSpecialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory()
        val testSubject =
            createTestSubject(fakeAccountManager, fakeBackendStorageFactory, fakeSpecialFolderUpdaterFactory)
        val folder = createRemoteFolder()

        // Act
        val outcome = testSubject(AccountIdFactory.of(accountUuid), folder)

        // Assert
        assertThat(outcome)
            .isInstanceOf<Outcome.Failure<SetAccountFolderOutcome.Error>>()
            .prop(name = "error") { it.error }
            .isInstanceOf<SetAccountFolderOutcome.Error.UnhandledError>()
            .prop("throwable") { it.throwable }
            .hasMessage(exception.message)

        assertThat(fakeBackendStorageFactory.backendFolderUpdater.changeFolderCalls)
            .containsExactly(
                FakeBackendFolderUpdater.ChangeFolderCall(
                    folderServerId = folder.serverId,
                    name = folder.name,
                    type = LegacyFolderType.ARCHIVE,
                ),
            )

        assertThat(fakeBackendStorageFactory.backendFolderUpdater.closeCalls).isEqualTo(1)

        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.setSpecialFolderCalls).isEmpty()
        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.awaitedSpecialFolderCalls).isEmpty()
        assertThat(fakeSpecialFolderUpdaterFactory.specialFolderUpdater.updateSpecialFoldersCalls).isEqualTo(0)
        assertThat(fakeAccountManager.savedAccounts).isEmpty()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `save waits for the selected account write after backend close and can retry the same folder`() = runTest {
        val accountId = AccountIdFactory.create()
        val accounts = FakeLegacyAccountManager(listOf(FakeLegacyAccount(id = accountId)))
        val backend = FakeBackendStorageFactory()
        val updaters = FakeSpecialFolderUpdaterFactory()
        val updater = updaters.specialFolderUpdater
        val folder = createRemoteFolder(id = 5L)
        val subject = SetArchiveFolder(accounts, backend, updaters, StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val writeFailure = IllegalStateException("Synthetic account storage failure")
        updater.awaitSave = {
            assertThat(backend.backendFolderUpdater.closeCalls).isEqualTo(1)
            release.await()
            throw writeFailure
        }
        val failedSave = async { subject(accountId, folder) }
        try {
            runCurrent()
            assertThat(updater.awaitedSpecialFolderCalls.size).isEqualTo(1)
            assertThat(failedSave.isCompleted).isEqualTo(false)
        } finally {
            release.complete(Unit)
        }
        assertThat(failedSave.await())
            .isInstanceOf<Outcome.Failure<SetAccountFolderOutcome.Error>>()
            .prop("error") { it.error }
            .isInstanceOf<SetAccountFolderOutcome.Error.UnhandledError>()
            .prop("throwable") { it.throwable }
            .isInstanceOf<IllegalStateException>()
            .hasMessage(writeFailure.message)

        updater.awaitSave = { assertThat(backend.backendFolderUpdater.closeCalls).isEqualTo(2) }
        assertThat(subject(accountId, folder)).isInstanceOf<Outcome.Success<SetAccountFolderOutcome.Success>>()
        val expected = FakeBackendFolderUpdater.ChangeFolderCall(folder.serverId, folder.name, LegacyFolderType.ARCHIVE)
        assertThat(backend.backendFolderUpdater.changeFolderCalls).containsExactly(expected, expected)
        val selection = FakeSpecialFolderUpdater.SetSpecialFolderCall(
            FolderType.ARCHIVE, folder.id, SpecialFolderSelection.MANUAL,
        )
        assertThat(updater.awaitedSpecialFolderCalls).containsExactly(selection, selection)
        assertThat(updater.setSpecialFolderCalls).isEmpty()
    }

    @Test
    fun `cancellation of the selected account write propagates`() = runTest {
        val accountId = AccountIdFactory.create()
        val updaters = FakeSpecialFolderUpdaterFactory()
        updaters.specialFolderUpdater.awaitSave = { throw CancellationException("Synthetic cancellation") }
        val subject = createTestSubject(listOf(FakeLegacyAccount(id = accountId)), specialFolderUpdaterFactory = updaters)

        val result = runCatching { subject(accountId, createRemoteFolder(id = 5L)) }

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf<CancellationException>()
    }

    private fun createTestSubject(
        accounts: List<LegacyAccount>,
        backendStorageFactory: FakeBackendStorageFactory = FakeBackendStorageFactory(),
        specialFolderUpdaterFactory: FakeSpecialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory(),
    ): SetArchiveFolder = createTestSubject(
        accountManager = FakeLegacyAccountManager(accounts),
        backendStorageFactory = backendStorageFactory,
        specialFolderUpdaterFactory = specialFolderUpdaterFactory,
    )

    private fun createTestSubject(
        accountManager: FakeLegacyAccountManager,
        backendStorageFactory: FakeBackendStorageFactory = FakeBackendStorageFactory(),
        specialFolderUpdaterFactory: FakeSpecialFolderUpdaterFactory = FakeSpecialFolderUpdaterFactory(),
    ): SetArchiveFolder {
        return SetArchiveFolder(
            accountManager = accountManager,
            backendStorageFactory = backendStorageFactory,
            specialFolderUpdaterFactory = specialFolderUpdaterFactory,
        )
    }

    private fun createRemoteFolder(
        id: Long = Random.nextLong(),
        serverId: String = "remote_folder_$id",
        name: String = serverId,
    ): RemoteFolder = RemoteFolder(
        id = id,
        serverId = serverId,
        name = name,
        type = FolderType.ARCHIVE,
    )
}
