package app.smallthings.email.legacy.message

import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.helper.ListHeaders
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.testing.message.buildMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import org.mockito.kotlin.any
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.annotation.Config

private const val IDENTITY_EMAIL_ADDRESS = "myself@domain.example"

@Config(sdk = [28])
class LegacyReplyActionAvailabilityTest : RobolectricTest() {

    private val accountId = AccountIdFactory.create()
    private val account = createAccount()
    private val replyActionStrategy = LegacyReplyActionStrategy(ReplyToParser())

    @Test
    fun `reply actions match full recipient selection at the address boundaries`() {
        val cases = mapOf(
            "explicit Reply-To before List-Post" to buildMessage {
                header("From", IDENTITY_EMAIL_ADDRESS)
                header("Reply-To", "author@domain.example")
                header("List-Post", "<mailto:list@domain.example>")
            },
            "List-Post before sender" to buildMessage {
                header("From", "author@domain.example")
                header("List-Post", "<mailto:list@domain.example>")
            },
            "malformed List-Post falls back to sender" to buildMessage {
                header("From", "author@domain.example")
                header("List-Post", "invalid list-post")
            },
            "case-insensitive own addresses across multiple identities" to buildMessage {
                header("From", "MYSELF@DOMAIN.EXAMPLE")
                header("To", "recipient@domain.example")
                header("Cc", FakeLegacyAccount.ACCOUNT_EMAIL.uppercase())
            },
            "duplicate initial addresses still count separately" to buildMessage {
                header("Reply-To", "author@domain.example, author@domain.example")
            },
            "exact additional duplicates count once" to buildMessage {
                header("From", "Author <author@domain.example>")
                header("To", "Author <author@domain.example>")
                header("Cc", "Author <author@domain.example>")
            },
            "different names for the same mailbox count separately" to buildMessage {
                header("From", "Author <author@domain.example>")
                header("To", "Other name <author@domain.example>")
            },
            "different case for external recipients counts separately" to buildMessage {
                header("From", "author@domain.example")
                header("To", "AUTHOR@DOMAIN.EXAMPLE")
            },
            "one additional address and no initial recipient" to buildMessage {
                header("To", "recipient@domain.example")
            },
            "two additional addresses and no initial recipient" to buildMessage {
                header("To", "recipient@domain.example")
                header("Cc", "other@domain.example")
            },
        )

        for ((case, message) in cases) {
            val expected = fullRecipientReplyActions(account, message)
            assertEquals(expected, replyActionStrategy.getReplyActions(account, message), case)
        }
    }

    @Test
    fun `action availability stops checking identities once two recipients are known`() {
        val baselineMessage = spy(largeMailingListMessage())
        val baselineAccount = spy(account)
        val expected = fullRecipientReplyActions(baselineAccount, baselineMessage)
        assertEquals(ReplyActions(ReplyAction.REPLY, listOf(ReplyAction.REPLY_ALL)), expected)
        verify(baselineMessage, times(2)).getHeader(ListHeaders.LIST_POST_HEADER)
        verify(baselineAccount, times(259)).isAnIdentity(any<Address>())

        val optimizedMessage = spy(largeMailingListMessage())
        val optimizedAccount = spy(account)
        assertEquals(expected, replyActionStrategy.getReplyActions(optimizedAccount, optimizedMessage))
        verify(optimizedMessage).getHeader(ListHeaders.LIST_POST_HEADER)
        verify(optimizedAccount, times(2)).isAnIdentity(any<Address>())
    }

    private fun largeMailingListMessage() = buildMessage {
        header("From", "author@domain.example")
        header("List-Post", "<mailto:list@domain.example>")
        header("To", (1..256).joinToString { "recipient$it@domain.example" })
    }

    private fun fullRecipientReplyActions(account: LegacyAccount, message: Message): ReplyActions {
        val parser = ReplyToParser()
        val reply = parser.getRecipientsToReplyTo(message, account)
        val replyAll = parser.getRecipientsToReplyAllTo(message, account)
        return when {
            replyAll.to.size + replyAll.cc.size > 1 ->
                ReplyActions(defaultAction = ReplyAction.REPLY, additionalActions = listOf(ReplyAction.REPLY_ALL))
            reply.to.isEmpty() -> ReplyActions(defaultAction = null)
            else -> ReplyActions(defaultAction = ReplyAction.REPLY)
        }
    }

    private fun createAccount(): LegacyAccount {
        return FakeLegacyAccount.ACCOUNT.copy(
            identities = FakeLegacyAccount.ACCOUNT.identities
                + Identity(email = IDENTITY_EMAIL_ADDRESS),
        )
    }
}
