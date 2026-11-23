package app.smallthings.email.visual

import android.view.View
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NewMessageItem
import app.smallthings.email.feature.mail.message.list.ui.component.organism.ReadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.component.organism.UnreadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.state.Account
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressStyle
import app.smallthings.email.feature.mail.message.list.ui.state.ComposedAddressUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Actual message-row renderers with in-memory account value objects and no message store. */
@OptIn(ExperimentalUuidApi::class)
internal object MessageRowVisualFixtures {
    val ids = setOf("message-row-new", "message-row-unread", "message-row-read")

    fun create(host: FragmentActivity, id: String): View {
        require(id in ids)
        val state = message(id)
        val indicator = MessageItemAccountIndicator(state.account.color)
        return when (id) {
            "message-row-new" -> NewMessageItem(host, state, preferences, indicator, {}, {}, {}, {})
            "message-row-read" -> ReadMessageItem(host, state, preferences, indicator, {}, {}, {}, {})
            else -> UnreadMessageItem(host, state, preferences, indicator, {}, {}, {}, {})
        }
    }

    val preferences = MessageListPreferences(
        UiDensity.Compact, true, true, true, true, true, 2, MessageListDateTimeFormat.Contextual,
    )

    fun message(id: String): MessageItemUi {
        require(id in ids)
        val account = Account(AccountId(Uuid.parse("11111111-1111-4111-8111-111111111111")), 0xff4b6cb7.toInt())
        return MessageItemUi(
            state = when (id) {
                "message-row-new" -> MessageItemUi.State.New
                "message-row-read" -> MessageItemUi.State.Read
                else -> MessageItemUi.State.Unread
            },
            id = id,
            messageReference = id,
            account = account,
            senders = ComposedAddressUi("Alex Example", ComposedAddressStyle.AllBold, Avatar.Monogram("AE"), account.color),
            subject = "Project update",
            excerpt = "A deterministic preview of the message body.",
            formattedReceivedAt = "09:41",
            hasAttachments = true,
            starred = true,
            encrypted = false,
            answered = false,
            forwarded = false,
            selected = false,
            threadCount = 12,
        )
    }
}
