package app.smallthings.email.legacy.ui.messagelist

import android.view.LayoutInflater
import android.view.View.OnClickListener
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.item.BannerInlineListInAppNotificationViewHolder
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.legacy.ui.messagelist.item.FooterViewHolder
import app.smallthings.email.legacy.ui.messagelist.item.MessageListViewHolder
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction

private const val FOOTER_ID = 1L
private const val IN_APP_NOTIFICATION_BANNER_INLINE_LIST_ID = -1L

private const val TYPE_MESSAGE = 0
private const val TYPE_FOOTER = 1
private const val TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST = 2

@Suppress("LongParameterList")
class MessageListAdapter internal constructor(
    private val layoutInflater: LayoutInflater,
    private val listItemListener: MessageListItemActionListener,
    private val appearance: () -> MessageListAppearance,
    private val themeProvider: FeatureThemeProvider,
    private val featureFlagProvider: FeatureFlagProvider,
    private val contactsPictureLoader: ContactPictureLoader,
    private val formatDate: (Long) -> String,
) : RecyclerView.Adapter<MessageListViewHolder>() {

    var viewItems: List<MessageListViewItem> = emptyList()
        set(value) {
            val oldMessageList = field
            if (oldMessageList == value) return

            field = value
            messagePositions = buildMap {
                value.forEachIndexed { position, viewItem ->
                    if (viewItem is MessageListViewItem.Message) put(viewItem.item.uniqueId, position)
                }
            }

            if (selected.isNotEmpty()) {
                val retainedSelection = selected.intersect(messagePositions.keys)
                if (retainedSelection == selected) {
                    selectedCount = calculateSelectionCount()
                } else {
                    selected = retainedSelection
                }
            }

            val diffResult = DiffUtil.calculateDiff(
                MessageListDiffCallback(oldMessageList = oldMessageList, newMessageList = value),
            )
            diffResult.dispatchUpdatesTo(this)
        }

    private var messagePositions = emptyMap<Long, Int>()

    var activeMessage: MessageReference? = null
        set(value) {
            if (value == field) return

            val oldPosition = getPosition(field)
            val newPosition = getPosition(value)

            field = value

            oldPosition?.let { position -> notifyItemChanged(position) }
            newPosition?.let { position -> notifyItemChanged(position) }
        }

    var selected: Set<Long> = emptySet()
        private set(value) {
            if (value == field) return

            val previous = field
            field = value
            selectedCount = calculateSelectionCount()

            // Selection removed
            previous.asSequence()
                .filter { uniqueId -> uniqueId !in value }
                .mapNotNull(messagePositions::get)
                .forEach { position ->
                    notifyItemChanged(position)
                }

            // Selection added
            value.asSequence()
                .filter { uniqueId -> uniqueId !in previous }
                .mapNotNull(messagePositions::get)
                .forEach { position ->
                    notifyItemChanged(position)
                }
        }

    val selectedMessages: List<MessageListItem>
        get() = selected.mapNotNull(::getItemById)

    val isAllSelected: Boolean
        get() = selected.isNotEmpty() && selected.size == messagePositions.size

    var selectedCount: Int = 0
        private set

    private val footerClickListener = OnClickListener {
        listItemListener.onFooterClicked()
    }

    private val isInAppNotificationEnabled: Boolean
        get() = featureFlagProvider
            .provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS) == FeatureFlagResult.Enabled

    init {
        setHasStableIds(true)
    }

    override fun getItemCount(): Int = viewItems.size

    override fun getItemId(position: Int): Long {
        return viewItems[position].viewId
    }

    override fun getItemViewType(position: Int): Int {
        return viewItems[position].viewType
    }

    fun refreshFormattedDates() {
        notifyItemRangeChanged(0, itemCount)
    }

    private fun getItem(position: Int): MessageListItem = (viewItems[position] as MessageListViewItem.Message).item

    fun getItemById(uniqueId: Long): MessageListItem? {
        return messagePositions[uniqueId]?.let(::getItem)
    }

    fun getItem(messageReference: MessageReference): MessageListItem? {
        return getPosition(messageReference)?.let(::getItem)
    }

    fun getPosition(messageListItem: MessageListItem): Int? {
        return messagePositions[messageListItem.uniqueId]?.takeIf { position ->
            val current = getItem(position)
            current.account.id == messageListItem.account.id &&
                current.folderId == messageListItem.folderId &&
                current.messageUid == messageListItem.messageUid
        }
    }

    private fun getPosition(messageReference: MessageReference?): Int? {
        if (messageReference == null) return null

        return viewItems
            .indexOfFirst { viewItem ->
                viewItem is MessageListViewItem.Message && viewItem.item.let {
                    messageReference.equals(it.account.id, it.folderId, it.messageUid)
                }
            }
            .takeIf { it != -1 }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageListViewHolder {
        return when (viewType) {
            TYPE_MESSAGE -> createNativeMessageViewHolder(parent)

            TYPE_FOOTER -> FooterViewHolder.create(layoutInflater, parent, footerClickListener)

            TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST if isInAppNotificationEnabled ->
                BannerInlineListInAppNotificationViewHolder(
                    view = FrameLayout(parent.context),
                    eventFilter = listItemListener::filterInAppNotificationEvents,
                    onNotificationActionClick = listItemListener::onNotificationActionClicked,
                )

            else -> error("Unsupported type: $viewType")
        }
    }

    private fun createNativeMessageViewHolder(parent: ViewGroup): MessageListViewHolder =
        NativeMessageViewHolder.create(
            context = parent.context,
            themeProvider = themeProvider,
            contactsPictureLoader = contactsPictureLoader,
            onClick = { listItemListener.onMessageClicked(it) },
            onLongClick = { listItemListener.onToggleMessageSelection(it) },
            onFavouriteClick = { listItemListener.onToggleMessageFlag(it) },
            onAvatarClick = { listItemListener.onToggleMessageSelection(it) },
            appearance = appearance,
        )

    override fun onBindViewHolder(holder: MessageListViewHolder, position: Int) {
        when (val viewType = getItemViewType(position)) {
            TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST if isInAppNotificationEnabled ->
                (holder as BannerInlineListInAppNotificationViewHolder).bind()

            TYPE_MESSAGE -> {
                val messageListItem = getItem(position)
                val formattedMessageListItem = messageListItem.withFormattedDate()
                (holder as NativeMessageViewHolder).bind(
                    item = formattedMessageListItem,
                    isActive = isActiveMessage(messageListItem),
                    isSelected = isSelected(messageListItem),
                )
            }

            TYPE_FOOTER -> {
                val footerViewHolder = holder as FooterViewHolder
                val footer = viewItems[position] as MessageListViewItem.Footer
                footerViewHolder.bind(footer.text)
            }

            else -> {
                error("Unsupported type: $viewType")
            }
        }
    }

    override fun onViewRecycled(holder: MessageListViewHolder) {
        if (holder is NativeMessageViewHolder) holder.recycle()
        super.onViewRecycled(holder)
    }

    private fun isActiveMessage(item: MessageListItem): Boolean {
        val activeMessage = this.activeMessage ?: return false

        return item.account.id == activeMessage.accountId &&
            item.folderId == activeMessage.folderId &&
            item.messageUid == activeMessage.uid
    }

    private fun MessageListItem.withFormattedDate(): MessageListItem {
        return copy(displayMessageDateTime = formatDate(messageDate))
    }

    fun isSelected(item: MessageListItem): Boolean {
        return item.uniqueId in selected
    }

    fun toggleSelection(item: MessageListItem) {
        if (getPosition(item) == null) {
            // MessageListItem is no longer in the list
            return
        }

        if (item.uniqueId in selected) {
            deselectMessage(item)
        } else {
            selectMessage(item)
        }
    }

    fun selectMessage(item: MessageListItem) {
        if (getPosition(item) != null) selected = selected + item.uniqueId
    }

    fun deselectMessage(item: MessageListItem) {
        selected = selected - item.uniqueId
    }

    fun selectAll() {
        selected = messagePositions.keys.toSet()
    }

    fun clearSelected() {
        selected = emptySet()
    }

    fun restoreSelected(selectedIds: Set<Long>) {
        if (selectedIds.isEmpty()) {
            clearSelected()
        } else {
            selected = selectedIds.intersect(messagePositions.keys)
        }
    }

    private fun calculateSelectionCount(): Int {
        return when {
            selected.isEmpty() -> 0
            !appearance().showingThreadedList -> selected.size
            else -> selected.sumOf { uniqueId -> getItemById(uniqueId)?.threadCount?.coerceAtLeast(1) ?: 0 }
        }
    }
}

private class MessageListDiffCallback(
    private val oldMessageList: List<MessageListViewItem>,
    private val newMessageList: List<MessageListViewItem>,
) : DiffUtil.Callback() {
    override fun getOldListSize(): Int = oldMessageList.size

    override fun getNewListSize(): Int = newMessageList.size

    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
        val oldItem = oldMessageList[oldItemPosition]
        val newItem = newMessageList[newItemPosition]
        return when (oldItem) {
            is MessageListViewItem.InAppNotificationBannerList
                if newItem is MessageListViewItem.InAppNotificationBannerList -> true

            is MessageListViewItem.Message
                if newItem is MessageListViewItem.Message -> oldItem.item.uniqueId == newItem.item.uniqueId

            is MessageListViewItem.Footer if newItem is MessageListViewItem.Footer -> true
            else -> false
        }
    }

    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
        return oldMessageList[oldItemPosition] == newMessageList[newItemPosition]
    }
}

interface MessageListItemActionListener {
    fun onMessageClicked(messageListItem: MessageListItem)
    fun onToggleMessageSelection(item: MessageListItem)
    fun onToggleMessageFlag(item: MessageListItem)
    fun onFooterClicked()
    fun filterInAppNotificationEvents(notification: InAppNotification): Boolean
    fun onNotificationActionClicked(action: NotificationAction)
}

sealed interface MessageListViewItem {
    val viewId: Long
    val viewType: Int

    data object InAppNotificationBannerList : MessageListViewItem {
        override val viewId: Long = IN_APP_NOTIFICATION_BANNER_INLINE_LIST_ID
        override val viewType: Int = TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST
    }

    data class Message(val item: MessageListItem) : MessageListViewItem {
        override val viewId: Long get() = item.uniqueId
        override val viewType: Int = TYPE_MESSAGE
    }

    data class Footer(val text: String) : MessageListViewItem {
        override val viewId: Long = FOOTER_ID
        override val viewType: Int = TYPE_FOOTER
    }
}
