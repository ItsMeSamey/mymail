package app.smallthings.email.feature.mail.message.list.internal.ui.component

import android.content.Context
import android.view.View
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NewMessageItem
import app.smallthings.email.feature.mail.message.list.ui.component.organism.ReadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.component.organism.UnreadMessageItem
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

internal fun MessageListItem(
    context: Context,
    message: MessageItemUi,
    showAccountIndicator: Boolean,
    preferences: MessageListPreferences,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteClick: () -> Unit,
): View {
    val indicator = if (showAccountIndicator) MessageItemAccountIndicator(message.account.color) else null
    val create = when (message.state) {
        MessageItemUi.State.New -> ::NewMessageItem
        MessageItemUi.State.Read -> ::ReadMessageItem
        MessageItemUi.State.Unread -> ::UnreadMessageItem
    }
    return create(context, message, preferences, indicator, onClick, onLongClick, onAvatarClick) { onFavouriteClick() }
}
