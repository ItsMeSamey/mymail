package app.smallthings.email.feature.mail.message.domain

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderId
import app.smallthings.email.feature.mail.message.MessageId
import app.smallthings.email.feature.mail.message.MessageServerId

interface MessageQueryRepository {
    suspend fun findIdByCriteria(
        accountId: AccountId,
        criteria: GetMessageIdCriteria,
    ): Outcome<MessageId?, MessageQueryError>
}

sealed interface MessageQueryError {
    val throwable: Throwable
}

data class GetMessageIdCriteria(val folderId: FolderId, val messageServerId: MessageServerId)
