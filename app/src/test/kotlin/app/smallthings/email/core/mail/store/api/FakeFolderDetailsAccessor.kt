package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository
import assertk.assertThat
import assertk.assertions.isSameInstanceAs
import kotlin.test.Test
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.fold
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

internal class FakeFolderDetailsAccessor(
    override val id: Long,
    override val name: String = "Folder",
    override val serverId: String? = "serverId",
    override val type: FolderType = FolderType.REGULAR,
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

internal class FakeMessageStoreFactory(
    private val messageStoresById: Map<AccountId, ListenableMessageStore>,
) : MessageStoreFactory {
    override fun create(accountId: AccountId): ListenableMessageStore =
        messageStoresById[accountId] ?: error("Account not found: $accountId")
}

internal class FakeRemoteFolderDetailsRepository(
    var outcome: Outcome<List<RemoteFolderDetails>, FolderError> = Outcome.Companion.success(emptyList()),
) : RemoteFolderDetailsRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError> =
        outcome

    var beforePushResult: suspend () -> Unit = {}
    override suspend fun getPushByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
        val snapshot = outcome
        beforePushResult()
        return snapshot.fold(
            onSuccess = { rows -> Outcome.success(rows.filter { it.isPushEnabled }.map { it.folder }) },
            onFailure = { error -> Outcome.failure(error) },
        )
    }
}

class MessageStoreManagerTest {

    private val accountId = AccountIdFactory.create()
    private val messageStore1 = mock<ListenableMessageStore>(name = "messageStore1")
    private val messageStore2 = mock<ListenableMessageStore>(name = "messageStore2")
    private val messageStoreFactory = mock<MessageStoreFactory> {
        on { create(accountId) } doReturn messageStore1 doReturn messageStore2
    }

    @Test
    fun `MessageStore instance is reused`() {
        val messageStoreManager = MessageStoreManager(messageStoreFactory)

        assertThat(messageStoreManager.getMessageStore(accountId)).isSameInstanceAs(messageStore1)
        assertThat(messageStoreManager.getMessageStore(accountId)).isSameInstanceAs(messageStore1)
    }

    @Test
    fun `MessageStore instance is removed when removeMessageStore is called`() {
        val messageStoreManager = MessageStoreManager(messageStoreFactory)

        assertThat(messageStoreManager.getMessageStore(accountId)).isSameInstanceAs(messageStore1)

        messageStoreManager.removeMessageStore(accountId)

        assertThat(messageStoreManager.getMessageStore(accountId)).isSameInstanceAs(messageStore2)
    }
}
