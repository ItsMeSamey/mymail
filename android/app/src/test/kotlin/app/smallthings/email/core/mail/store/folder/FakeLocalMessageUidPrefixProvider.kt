package app.smallthings.email.legacy.core.mailstore.folder

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import net.thunderbird.components.core.outcome.Outcome

class FakeLocalMessageUidPrefixProvider : LocalMessageUidPrefixProvider {
    override fun get(): String = "FAKE"
}

class FakeOutboxFolderManager @JvmOverloads constructor(
    private val outboxFolderId: Long = 1L,
    private val outboxIdMapping: MutableMap<AccountId, Long> = mutableMapOf(),
) : OutboxFolderManager {
    override suspend fun getOutboxFolderId(
        accountId: AccountId,
        createIfMissing: Boolean,
    ): Long {
        return if (createIfMissing) {
            outboxIdMapping.getOrPut(key = accountId) { outboxFolderId }
        } else {
            outboxIdMapping.getOrDefault(
                key = accountId,
                defaultValue = -1,
            )
        }
    }

    override suspend fun createOutboxFolder(accountId: AccountId): Outcome<Long, Exception> {
        outboxIdMapping[accountId] = outboxFolderId
        return Outcome.Success(outboxFolderId)
    }

    override suspend fun hasPendingMessages(accountId: AccountId): Boolean = accountId in outboxIdMapping
}
