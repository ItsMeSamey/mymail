package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator

/** RecyclerView bridge for the native message row. */
@Suppress("LongParameterList")
class NativeMessageViewHolder(
    private val container: FrameLayout,
    private val onClick: (MessageListItem) -> Unit,
    private val onLongClick: (MessageListItem) -> Unit,
    private val onAvatarClick: (MessageListItem) -> Unit,
    private val onFavouriteClick: (MessageListItem) -> Unit,
    private val appearance: () -> MessageListAppearance,
    private val contactRepository: ContactRepository,
    private val avatarMonogramCreator: AvatarMonogramCreator,
) : MessageListViewHolder(container) {
    var uniqueId: Long = -1L

    fun bind(item: MessageListItem, isActive: Boolean, isSelected: Boolean) {
        uniqueId = item.uniqueId
        container.removeAllViews()
        container.addView(
            MessageItemContent(
                context = container.context,
                item = item,
                isActive = isActive,
                isSelected = isSelected,
                contactRepository = contactRepository,
                avatarMonogramCreator = avatarMonogramCreator,
                onClick = { onClick(item) },
                onLongClick = { onLongClick(item) },
                onAvatarClick = { onAvatarClick(item) },
                onFavouriteClick = { onFavouriteClick(item) },
                appearance = appearance(),
            ),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    companion object {
        @Suppress("LongParameterList", "UNUSED_PARAMETER")
        fun create(
            context: Context,
            themeProvider: FeatureThemeProvider,
            contactRepository: ContactRepository,
            avatarMonogramCreator: AvatarMonogramCreator,
            onClick: (MessageListItem) -> Unit,
            onLongClick: (MessageListItem) -> Unit,
            onFavouriteClick: (MessageListItem) -> Unit,
            onAvatarClick: (MessageListItem) -> Unit,
            appearance: () -> MessageListAppearance,
        ): NativeMessageViewHolder {
            val container = FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return NativeMessageViewHolder(
                container, onClick, onLongClick, onAvatarClick, onFavouriteClick, appearance,
                contactRepository, avatarMonogramCreator,
            ).also { container.tag = it }
        }
    }
}
