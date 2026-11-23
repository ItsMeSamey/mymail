package app.smallthings.email.feature.mail.message.list.ui.component.organism

import android.content.Context
import android.view.View
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.config.MessageItemAccountIndicator
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

/** Native equivalent of the unread message row, using the shared mail data model. */
fun UnreadMessageItem(
    context: Context,
    state: MessageItemUi,
    preferences: MessageListPreferences,
    accountIndicator: MessageItemAccountIndicator?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAvatarClick: () -> Unit,
    onFavouriteChange: (Boolean) -> Unit,
    firstLineContentDescription: CharSequence? = null,
): View = NativeMessageItemView(
    context, state, preferences, accountIndicator,
    onClick, onLongClick, onAvatarClick, onFavouriteChange, firstLineContentDescription,
)
