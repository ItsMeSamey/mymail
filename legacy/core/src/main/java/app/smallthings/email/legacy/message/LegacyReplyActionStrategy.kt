package app.smallthings.email.legacy.message

import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy

/**
 * Figures out which reply actions are available to the user.
 */
class LegacyReplyActionStrategy(private val replyRoParser: ReplyToParser) :
    ReplyActionStrategy<LegacyAccount, Message> {
    override fun getReplyActions(
        account: LegacyAccount,
        message: Message,
    ): app.smallthings.email.feature.mail.message.reader.api.domain.ReplyActions {
        val recipientsToReplyTo = replyRoParser.getRecipientsToReplyTo(message, account)
        val recipientsToReplyAllTo = replyRoParser.getRecipientsToReplyAllTo(message, account)

        val replyToAllCount = recipientsToReplyAllTo.to.size + recipientsToReplyAllTo.cc.size
        return if (replyToAllCount <= 1) {
            if (recipientsToReplyTo.to.isEmpty()) {
                ReplyActions(defaultAction = null)
            } else {
                ReplyActions(defaultAction = ReplyAction.REPLY)
            }
        } else {
            ReplyActions(defaultAction = ReplyAction.REPLY, additionalActions = listOf(ReplyAction.REPLY_ALL))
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
