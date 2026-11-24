package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.FakeMessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.compat.legacy.mailstore.domain.GetFolderIdsForTypeUseCase
import app.smallthings.email.compat.legacy.mailstore.domain.SetPushForFolderUseCase
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEmpty
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.FolderType as LegacyMailFolderType
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID_OTHER_RAW
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID_RAW
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

private const val OUTBOX_FOLDER_ID = 100L
private const val INBOX_FOLDER_ID = 1L
private const val REGULAR_FOLDER_ID = 42L

@Suppress("MaxLineLength")
class DefaultFolderDetailsRepositoryTest {
    private val accountId = AccountIdFactory.of(ACCOUNT_ID_RAW)
    private val account = createLegacyAccount(accountId)
    private val messageStore = mock<ListenableMessageStore>()
    private val accountManager = FakeLegacyAccountManager(initialAccounts = listOf(account))
    private val messageStoreManager = MessageStoreManager(
        messageStoreFactory = FakeMessageStoreFactory(
            messageStoresById = mapOf(accountId to messageStore),
        ),
    )
    private val outboxFolderManager = FakeOutboxFolderManager(outboxFolderId = OUTBOX_FOLDER_ID)
    private val testSubject = DefaultFolderDetailsRepository(
        logger = TestLogger(),
        accountManager = accountManager,
        outboxFolderManager = outboxFolderManager,
        messageStoreManager = messageStoreManager,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `findById should return Failure with AccountNotFound when account does not exist`() = runTest {
        // Arrange
        val unknownAccountId = AccountIdFactory.of(ACCOUNT_ID_OTHER_RAW)

        // Act
        val result = testSubject.findById(unknownAccountId, REGULAR_FOLDER_ID)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.AccountNotFound::class)
    }

    @Test
    fun `findById should return Success with null when folder does not exist`() = runTest {
        // Arrange
        whenever(messageStore.getFolder<FolderDetails?>(eq(REGULAR_FOLDER_ID), any())).thenReturn(null)

        // Act
        val result = testSubject.findById(accountId, REGULAR_FOLDER_ID)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat((result as Outcome.Success).data).isNull()
    }

    @Test
    fun `findById should return Success with mapped folder details for a regular folder`() = runTest {
        // Arrange
        val accessor = FakeFolderDetailsAccessor(
            id = REGULAR_FOLDER_ID,
            name = "Regular",
            isInTopGroup = true,
            isSyncEnabled = true,
            isVisible = true,
            isNotificationsEnabled = false,
            isPushEnabled = true,
        )
        stubGetFolder(REGULAR_FOLDER_ID, accessor)

        // Act
        val result = testSubject.findById(accountId, REGULAR_FOLDER_ID)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Success::class)
        val folderDetails = (result as Outcome.Success).data
        assertThat(folderDetails?.folder?.id).isEqualTo(REGULAR_FOLDER_ID)
        assertThat(folderDetails?.folder?.name).isEqualTo("Regular")
        assertThat(folderDetails?.folder?.type).isEqualTo(FolderType.REGULAR)
        assertThat(folderDetails?.isInTopGroup).isEqualTo(true)
        assertThat(folderDetails?.isSyncEnabled).isEqualTo(true)
        assertThat(folderDetails?.isVisible).isEqualTo(true)
        assertThat(folderDetails?.isNotificationsEnabled).isEqualTo(false)
        assertThat(folderDetails?.isPushEnabled).isEqualTo(true)
    }

    @Test
    fun `findById should map folder type to INBOX when folder id matches account inbox folder id`() = runTest {
        // Arrange
        stubGetFolder(INBOX_FOLDER_ID, FakeFolderDetailsAccessor(id = INBOX_FOLDER_ID))

        // Act
        val result = testSubject.findById(accountId, INBOX_FOLDER_ID)

        // Assert
        val folderDetails = (result as Outcome.Success).data
        assertThat(folderDetails?.folder?.type).isEqualTo(FolderType.INBOX)
    }

    @Test
    fun `findById should map folder type to OUTBOX when folder id matches the outbox folder id`() = runTest {
        // Arrange
        stubGetFolder(OUTBOX_FOLDER_ID, FakeFolderDetailsAccessor(id = OUTBOX_FOLDER_ID))

        // Act
        val result = testSubject.findById(accountId, OUTBOX_FOLDER_ID)

        // Assert
        val folderDetails = (result as Outcome.Success).data
        assertThat(folderDetails?.folder?.type).isEqualTo(FolderType.OUTBOX)
    }

    @Test
    fun `update should update folder settings and return Success`() = runTest {
        // Arrange
        val folderDetails = createFolderDetails(id = REGULAR_FOLDER_ID)

        // Act
        val result = testSubject.update(accountId, folderDetails)

        // Assert
        verify(messageStore).updateFolderSettings(folderDetails)
        assertThat(result).isEqualTo(Outcome.success(Unit))
    }

    @Test
    fun `update should return Failure with AccountNotFound when account does not exist`() = runTest {
        // Arrange
        val unknownAccountId = AccountIdFactory.of(ACCOUNT_ID_OTHER_RAW)
        val folderDetails = createFolderDetails(id = REGULAR_FOLDER_ID)

        // Act
        val result = testSubject.update(unknownAccountId, folderDetails)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.AccountNotFound::class)
    }

    @Test
    fun `update should return Failure with FailedPrecondition when message store throws IllegalArgumentException`() =
        runTest {
            // Arrange
            val folderDetails = createFolderDetails(id = REGULAR_FOLDER_ID)
            doThrow(IllegalArgumentException("missing fields")).whenever(messageStore).updateFolderSettings(any())

            // Act
            val result = testSubject.update(accountId, folderDetails)

            // Assert
            assertThat(result).isInstanceOf(Outcome.Failure::class)
            assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.FailedPrecondition::class)
        }

    @Test
    fun `partial update should only apply the provided fields`() = runTest {
        // Arrange
        val partialUpdate = PartialUpdatableFolderDetails(folderId = REGULAR_FOLDER_ID, syncEnabled = true)

        // Act
        val result = testSubject.update(accountId, partialUpdate)

        // Assert
        verify(messageStore).setSyncEnabled(REGULAR_FOLDER_ID, true)
        verify(messageStore, never()).setVisible(any(), any())
        verify(messageStore, never()).setNotificationsEnabled(any(), any())
        verify(messageStore, never()).setPushEnabled(any(), any())
        assertThat(result).isEqualTo(Outcome.success(Unit))
    }

    @Test
    fun `partial top group update leaves other folder settings alone`() = runTest {
        val partialUpdate = PartialUpdatableFolderDetails(folderId = REGULAR_FOLDER_ID, inTopGroup = true)

        val result = testSubject.update(accountId, partialUpdate)

        assertThat(result).isEqualTo(Outcome.success(Unit))
        verify(messageStore).setInTopGroup(REGULAR_FOLDER_ID, true)
        verifyNoMoreInteractions(messageStore)
    }

    @Test
    fun `partial update should apply all fields when all are provided`() = runTest {
        // Arrange
        val partialUpdate = PartialUpdatableFolderDetails(
            folderId = REGULAR_FOLDER_ID,
            syncEnabled = false,
            visible = true,
            notificationsEnabled = false,
            isPushEnabled = true,
        )

        // Act
        val result = testSubject.update(accountId, partialUpdate)

        // Assert
        verify(messageStore).setSyncEnabled(REGULAR_FOLDER_ID, false)
        verify(messageStore).setVisible(REGULAR_FOLDER_ID, true)
        verify(messageStore).setNotificationsEnabled(REGULAR_FOLDER_ID, false)
        verify(messageStore).setPushEnabled(REGULAR_FOLDER_ID, true)
        assertThat(result).isEqualTo(Outcome.success(Unit))
    }

    @Test
    fun `partial update should return Failure with AccountNotFound when account does not exist`() = runTest {
        // Arrange
        val unknownAccountId = AccountIdFactory.of(ACCOUNT_ID_OTHER_RAW)
        val partialUpdate = PartialUpdatableFolderDetails(folderId = REGULAR_FOLDER_ID, syncEnabled = true)

        // Act
        val result = testSubject.update(unknownAccountId, partialUpdate)

        // Assert
        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.AccountNotFound::class)
    }

    @Test
    fun `partial update should return Failure with FailedPrecondition when message store throws IllegalArgumentException`() =
        runTest {
            // Arrange
            val partialUpdate = PartialUpdatableFolderDetails(folderId = REGULAR_FOLDER_ID, syncEnabled = true)
            doThrow(IllegalArgumentException("invalid state"))
                .whenever(messageStore).setSyncEnabled(any(), any())

            // Act
            val result = testSubject.update(accountId, partialUpdate)

            // Assert
            assertThat(result).isInstanceOf(Outcome.Failure::class)
            assertThat((result as Outcome.Failure).error).isInstanceOf(FolderError.FailedPrecondition::class)
        }

    @Test
    fun `SetPushForFolderUseCase should call setPushEnabled`() = runTest {
        // Setup fakes
        var folderAccessor = FakeFolderDetailsAccessor(
            id = INBOX_FOLDER_ID,
            isPushEnabled = false,
        )
        whenever(messageStore.setPushEnabled(folderId = INBOX_FOLDER_ID, enable = true)).then {
            folderAccessor = FakeFolderDetailsAccessor(
                id = INBOX_FOLDER_ID,
                isPushEnabled = true,
            )
        }

        // Get initial values
        stubGetFolder(INBOX_FOLDER_ID, folderAccessor)
        var inboxFolderDetails = (testSubject.findById(accountId, INBOX_FOLDER_ID) as Outcome.Success).data

        // Check that push has not been enabled yet
        assertThat(inboxFolderDetails?.isPushEnabled == true, name = "isPushEnabled before SetPushForFolderUseCase")
            .isFalse()

        // Call the same use case used in the account creation function to enable push
        SetPushForFolderUseCase(
            messageStoreManager,
        ).invoke(
            accountUuid = accountId,
            folderId = inboxFolderDetails?.folder?.id ?: 0L,
            enabled = true,
        )

        // Get updated folder details
        stubGetFolder(INBOX_FOLDER_ID, folderAccessor)
        inboxFolderDetails = (testSubject.findById(accountId, INBOX_FOLDER_ID) as Outcome.Success).data

        // Check folder's push settings changed
        assertThat(inboxFolderDetails?.isPushEnabled == true, name = "isPushEnabled after SetPushForFolderUseCase")
            .isTrue()
    }

    @Test
    fun `GetFolderIdsForTypeUseCase should return relevant message ids`() = runTest {
        // Setup
        val accessor = FakeFolderDetailsAccessor(
            id = REGULAR_FOLDER_ID,
            name = "Regular",
            type = LegacyMailFolderType.REGULAR,
            isInTopGroup = true,
            isSyncEnabled = true,
            isVisible = true,
            isNotificationsEnabled = false,
            isPushEnabled = true,
        )
        stubGetFolders(accessor)
        val testSubject = GetFolderIdsForTypeUseCase(messageStoreManager)

        // Test
        val folderList = testSubject.invoke(
            accountUuid = accountId,
            folderType = LegacyMailFolderType.REGULAR
        )
        assertThat(folderList).isNotEmpty()
        assertThat(folderList.first()).isEqualTo(REGULAR_FOLDER_ID)
    }

    @Test
    fun `GetFolderIdsForTypeUseCase should return no message ids if type does not match`() = runTest {
        // Setup
        val accessor = FakeFolderDetailsAccessor(
            id = INBOX_FOLDER_ID,
            name = "Inbox",
            type = LegacyMailFolderType.INBOX,
            isInTopGroup = true,
            isSyncEnabled = true,
            isVisible = true,
            isNotificationsEnabled = false,
            isPushEnabled = true,
        )
        stubGetFolders(accessor)
        val testSubject = GetFolderIdsForTypeUseCase(messageStoreManager)

        // Test
        val folderList = testSubject.invoke(
            accountUuid = accountId,
            folderType = LegacyMailFolderType.REGULAR
        )
        assertThat(folderList).isNotEmpty()
        assertThat(folderList.first()).isNull()
    }

    private fun stubGetFolder(folderId: Long, accessor: FolderDetailsAccessor) {
        whenever(messageStore.getFolder<FolderDetails?>(eq(folderId), any())).thenAnswer { invocation ->
            val mapper = invocation.getArgument<FolderMapper<FolderDetails?>>(1)
            mapper.map(accessor)
        }
    }
    private fun stubGetFolders(accessor: FolderDetailsAccessor) {
        whenever(messageStore.getFolders<FolderDetails>(eq(true), any())).thenAnswer { invocation ->
            val mapper = invocation.getArgument<FolderMapper<FolderDetails?>>(1)
            listOf(mapper.map(accessor))
        }
    }
}

private fun createFolderDetails(id: Long): FolderDetails {
    return FolderDetails(
        folder = Folder(
            id = id,
            name = "Folder",
            type = FolderType.REGULAR,
            isLocalOnly = false,
        ),
        isInTopGroup = false,
        isSyncEnabled = true,
        isVisible = true,
        isNotificationsEnabled = true,
        isPushEnabled = false,
    )
}

private fun createLegacyAccount(id: AccountId): LegacyAccount {
    return LegacyAccount(
        id = id,
        name = "Account",
        email = "user@example.com",
        profile = ProfileDto(
            id = id,
            name = "Account",
            color = 0,
            avatar = AvatarDto(
                accountId = id,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "A",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        ),
        incomingServerSettings = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        ),
        outgoingServerSettings = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        ),
        identities = listOf(Identity(name = "Account", email = "user@example.com")),
        inboxFolderId = INBOX_FOLDER_ID,
    )
}

private class FakeFolderDetailsAccessor(
    override val id: Long,
    override val name: String = "Folder",
    override val serverId: String? = "serverId",
    override val type: LegacyMailFolderType = LegacyMailFolderType.REGULAR,
    override val isLocalOnly: Boolean = false,
    override val isInTopGroup: Boolean = false,
    override val isSyncEnabled: Boolean = true,
    override val isVisible: Boolean = true,
    override val isNotificationsEnabled: Boolean = true,
    override val isPushEnabled: Boolean = false,
    override val visibleLimit: Int = 25,
    override val moreMessages: MoreMessages = MoreMessages.UNKNOWN,
    override val lastChecked: Long? = null,
    override val unreadMessageCount: Int = 0,
    override val starredMessageCount: Int = 0,
) : FolderDetailsAccessor {
    override fun serverIdOrThrow(): String = serverId ?: error("serverId is null")
}

private class FakeOutboxFolderManager(
    private val outboxFolderId: Long,
) : OutboxFolderManager {
    override suspend fun getOutboxFolderId(accountId: AccountId, createIfMissing: Boolean): Long = outboxFolderId
    override suspend fun createOutboxFolder(accountId: AccountId): Outcome<Long, Exception> =
        error("Not implemented")

    override suspend fun hasPendingMessages(accountId: AccountId): Boolean = error("Not implemented")
}
