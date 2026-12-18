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
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

private const val INBOX_FOLDER_ID = 1L
private const val ARCHIVE_FOLDER_ID = 2L

@Suppress("MaxLineLength")
class DefaultRemoteFolderDetailsRepositoryTest {
    private val accountId = ACCOUNT_ID
    private val messageStore = mock<ListenableMessageStore>()
    private val messageStoreFactory = FakeMessageStoreFactory(
        messageStoresById = mapOf(accountId to messageStore),
    )
    private val messageStoreManager = MessageStoreManager(messageStoreFactory)
    private val testSubject = DefaultRemoteFolderDetailsRepository(
        logger = TestLogger(),
        messageStoreManager = messageStoreManager,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `push reads use the compact store projection and propagate failures`() = runTest {
        val row = RemoteFolder(INBOX_FOLDER_ID, "INBOX", "Inbox", FolderType.INBOX)
        whenever(messageStore.getPushFolders()).thenReturn(listOf(row)).thenThrow(MessagingException("read failed"))
        assertThat(testSubject.getPushByAccountId(accountId)).isEqualTo(Outcome.success(listOf(row)))
        val failure = testSubject.getPushByAccountId(accountId)
        assertThat((failure as Outcome.Failure).error).isInstanceOf(FolderError.FailedToQueryDatabase::class)
    }

    @Test
    fun `getAllByAccountId should return Success with all remote folder details`() = runTest {
        // Arrange
        stubGetFolders(
            FakeFolderDetailsAccessor(
                id = INBOX_FOLDER_ID,
                name = "Inbox",
                isInTopGroup = true,
                isSyncEnabled = true,
                isVisible = true,
                isNotificationsEnabled = false,
                isPushEnabled = true,
            ),
            FakeFolderDetailsAccessor(
                id = ARCHIVE_FOLDER_ID,
                name = "Archive",
                isInTopGroup = false,
                isSyncEnabled = false,
                isVisible = false,
                isNotificationsEnabled = false,
                isPushEnabled = false,
            ),
        )

        // Act
        val result = testSubject.getAllByAccountId(accountId)

        // Assert
        assertThat(result).isEqualTo(
            Outcome.success(
                listOf(
                    RemoteFolderDetails(
                        folder = RemoteFolder(
                            id = INBOX_FOLDER_ID,
                            serverId = "serverId",
                            name = "Inbox",
                            type = FolderType.REGULAR,
                        ),
                        isInTopGroup = true,
                        isSyncEnabled = true,
                        isVisible = true,
                        isNotificationsEnabled = false,
                        isPushEnabled = true,
                    ),
                    RemoteFolderDetails(
                        folder = RemoteFolder(
                            id = ARCHIVE_FOLDER_ID,
                            serverId = "serverId",
                            name = "Archive",
                            type = FolderType.REGULAR,
                        ),
                        isInTopGroup = false,
                        isSyncEnabled = false,
                        isVisible = false,
                        isNotificationsEnabled = false,
                        isPushEnabled = false,
                    ),
                ),
            ),
        )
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
            val exception = MessagingException("failed to fetch folder details")
            doThrow(exception).whenever(messageStore).getFolders<RemoteFolderDetails>(any(), any())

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
        whenever(messageStore.getFolders<RemoteFolderDetails>(eq(true), any())).thenAnswer { invocation ->
            val mapper = invocation.getArgument<FolderMapper<RemoteFolderDetails>>(1)
            accessors.map { mapper.map(it) }
        }
    }
}
