package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import smallthingz.ui.components.NativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import android.view.ViewGroup
import android.widget.FrameLayout
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider

/** RecyclerView bridge for the native message row. */
@Suppress("LongParameterList")
class NativeMessageViewHolder(
    private val container: FrameLayout,
    private val onClick: (MessageListItem) -> Unit,
    private val onLongClick: (MessageListItem) -> Unit,
    private val onAvatarClick: (MessageListItem) -> Unit,
    private val onFavouriteClick: (MessageListItem) -> Unit,
    private val appearance: () -> MessageListAppearance,
    private val contactsPictureLoader: ContactPictureLoader,
    private val resolveColors: (Context) -> NativeColorScheme = Context::nativeColorScheme,
) : MessageListViewHolder(container) {
    var uniqueId: Long = -1L
        private set
    private var boundItem: MessageListItem? = null
    private var row: NativeMessageItemView? = null
    private val click = { boundItem?.let(onClick); Unit }
    private val longClick = { boundItem?.let(onLongClick); Unit }
    private val avatarClick = { boundItem?.let(onAvatarClick); Unit }
    private val favouriteClick: (Boolean) -> Unit = { boundItem?.let(onFavouriteClick); Unit }

    fun bind(item: MessageListItem, isActive: Boolean, isSelected: Boolean) {
        val previous = boundItem
        val identityChanged = previous == null || previous.uniqueId != item.uniqueId ||
            previous.account.id != item.account.id || previous.folderId != item.folderId ||
            previous.messageUid != item.messageUid
        if (identityChanged) {
            boundItem = null
            row?.cancelBindingInput()
        }
        boundItem = item
        uniqueId = item.uniqueId
        val retained = row
        val updated = MessageItemContent(
            context = container.context, item = item, isActive = isActive, isSelected = isSelected,
            contactsPictureLoader = contactsPictureLoader,
            onClick = click, onLongClick = longClick, onAvatarClick = avatarClick,
            onFavouriteClick = favouriteClick, appearance = appearance(), recycledView = retained,
            resolveColors = resolveColors,
        )
        row = updated
        if (retained == null) {
            container.addView(updated, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
    }

    fun recycle() {
        boundItem = null
        uniqueId = -1L
        row?.unbind()
    }

    companion object {
        @Suppress("LongParameterList", "UNUSED_PARAMETER")
        fun create(
            context: Context,
            themeProvider: FeatureThemeProvider,
            contactsPictureLoader: ContactPictureLoader,
            onClick: (MessageListItem) -> Unit,
            onLongClick: (MessageListItem) -> Unit,
            onFavouriteClick: (MessageListItem) -> Unit,
            onAvatarClick: (MessageListItem) -> Unit,
            appearance: () -> MessageListAppearance,
            resolveColors: (Context) -> NativeColorScheme = Context::nativeColorScheme,
        ): NativeMessageViewHolder {
            val container = FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return NativeMessageViewHolder(
                container, onClick, onLongClick, onAvatarClick, onFavouriteClick, appearance,
                contactsPictureLoader, resolveColors,
            ).also { container.tag = it }
        }
    }
}
