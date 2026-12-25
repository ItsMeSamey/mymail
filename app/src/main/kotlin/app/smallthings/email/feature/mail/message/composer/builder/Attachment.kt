package app.smallthings.email.legacy.message

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy
import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Message

interface Attachment {
    val state: LoadingState
    val fileName: String?
    val contentType: String?
    val name: String?
    val size: Long?
    val isInternalAttachment: Boolean

    enum class LoadingState {
        URI_ONLY,
        METADATA,
        COMPLETE,
        CANCELLED,
    }
}

class ComposePgpEnableByDefaultDecider {
    fun shouldEncryptByDefault(localMessage: Message?) = messageIsEncrypted(localMessage)

    private fun messageIsEncrypted(localMessage: Message?) =
        localMessage?.let {
            MessageCryptoStructureDetector.findMultipartEncryptedParts(it).isNotEmpty()
        } ?: false
}

interface CryptoStatus {
    val openPgpKeyId: Long?
    fun isProviderStateOk(): Boolean
    val isSenderPreferEncryptMutual: Boolean
    val isEncryptionEnabled: Boolean
    val isPgpInlineModeEnabled: Boolean
    val isSignOnly: Boolean
    fun isSigningEnabled(): Boolean
    fun payloadPlan(draft: Boolean): Int
    fun isUserChoice(): Boolean
    val isReplyToEncrypted: Boolean
    fun hasRecipients(): Boolean
    val isEncryptAllDrafts: Boolean
    val isEncryptSubject: Boolean
    fun getRecipientAddresses(): Array<String>
}

/**
 * Figures out which reply actions are available to the user.
 */
class LegacyReplyActionStrategy(private val replyRoParser: ReplyToParser) :
    ReplyActionStrategy<LegacyAccount, Message> {
    override fun getReplyActions(
        account: LegacyAccount,
        message: Message,
    ): app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions {
        val replyTo = replyRoParser.getRecipientsToReplyTo(message, account)
        return when {
            replyRoParser.hasMultipleReplyAllRecipients(message, account, replyTo) ->
                ReplyActions(defaultAction = ReplyAction.REPLY, additionalActions = listOf(ReplyAction.REPLY_ALL))
            replyTo.to.isEmpty() -> ReplyActions(defaultAction = null)
            else -> ReplyActions(defaultAction = ReplyAction.REPLY)
        }
    }
}

@Deprecated(
    message = "Use app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions instead.",
    replaceWith = ReplaceWith(
        expression = "ReplyActions",
        "app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions",
    ),
)
typealias ReplyActions = app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions

@Deprecated(
    message = "Use app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction instead.",
    replaceWith = ReplaceWith(
        expression = "ReplyAction",
        "app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction",
    ),
)
typealias ReplyAction = app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
