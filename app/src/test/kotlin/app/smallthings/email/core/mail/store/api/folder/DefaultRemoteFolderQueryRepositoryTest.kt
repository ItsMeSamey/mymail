package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.FakeFolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FakeMessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID_OTHER_RAW
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.exception.MessagingException
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

private const val INBOX_FOLDER_ID = 1L
private const val ARCHIVE_FOLDER_ID = 2L

@Suppress("MaxLineLength")
class DefaultRemoteFolderQueryRepositoryTest {
    private val accountId = ACCOUNT_ID
    private val messageStore = mock<ListenableMessageStore>()
    private val messageStoreFactory = FakeMessageStoreFactory(
        messageStoresById = mapOf(accountId to messageStore),
    )
    private val messageStoreManager = MessageStoreManager(messageStoreFactory)
    private val testSubject = DefaultRemoteFolderQueryRepository(
        logger = TestLogger(),
        messageStoreManager = messageStoreManager,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `getAllByAccountId should return Success with all remote folders`() = runTest {
        // Arrange
        stubGetFolders(
            FakeFolderDetailsAccessor(id = INBOX_FOLDER_ID, name = "Inbox"),
            FakeFolderDetailsAccessor(id = ARCHIVE_FOLDER_ID, name = "Archive"),
        )

        // Act
        val result = testSubject.getAllByAccountId(accountId)

        // Assert
        assertThat(result).isEqualTo(
            Outcome.success(
                listOf(
                    RemoteFolder(
                        id = INBOX_FOLDER_ID,
                        serverId = "serverId",
                        name = "Inbox",
                        type = FolderType.REGULAR,
                    ),
                    RemoteFolder(
                        id = ARCHIVE_FOLDER_ID,
                        serverId = "serverId",
                        name = "Archive",
                        type = FolderType.REGULAR,
                    ),
                ),
            ),
        )
    }

    @Test
    fun `remote folders preserve their type except the local-only Outbox role`() = runTest {
        val folders = FolderType.entries.mapIndexed { index, type ->
            FakeFolderDetailsAccessor(id = index.toLong(), name = type.name, type = type)
        }
        stubGetFolders(*folders.toTypedArray())

        val expected = folders.map {
            val type = if (it.type == FolderType.OUTBOX) FolderType.REGULAR else it.type
            RemoteFolder(id = it.id, serverId = it.serverIdOrThrow(), name = it.name, type = type)
        }
        assertThat(testSubject.getAllByAccountId(accountId)).isEqualTo(Outcome.success(expected))
    }

    @Test
    fun `getAllByAccountId should return Success with an empty list when there are no folders`() = runTest {
        // Arrange
        stubGetFolders()

        // Act
        val result = testSubject.getAllByAccountId(accountId)

        // Assert
        assertThat(result).isEqualTo(Outcome.success(emptyList()))
    }

    @Test
    fun `getAllByAccountId should return Failure with AccountNotFound when account does not exist`() = runTest {
        // Arrange
        val unknownAccountId = AccountIdFactory.of(ACCOUNT_ID_OTHER_RAW)

        // Act
        val result = testSubject.getAllByAccountId(unknownAccountId)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.AccountNotFound::class)
    }

    @Test
    fun `getAllByAccountId should return Failure with FailedToQueryDatabase when the message store throws MessagingException`() =
        runTest {
            // Arrange
            val exception = MessagingException("failed to fetch folders")
            doThrow(exception).whenever(messageStore).getFolders<RemoteFolder>(any(), any())

            // Act
            val result = testSubject.getAllByAccountId(accountId)

            // Assert
            assertThat(result).isEqualTo(
                Outcome.failure(
                    FolderError.FailedToQueryDatabase(message = "Failed to query database.", throwable = exception),
                ),
            )
        }

    private fun stubGetFolders(vararg accessors: FolderDetailsAccessor) {
        whenever(messageStore.getFolders<RemoteFolder>(eq(true), any())).thenAnswer { invocation ->
            val mapper = invocation.getArgument<FolderMapper<RemoteFolder>>(1)
            accessors.map { mapper.map(it) }
        }
    }
}

