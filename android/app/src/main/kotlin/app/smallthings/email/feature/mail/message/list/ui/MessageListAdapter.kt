package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import android.content.Context
import android.view.LayoutInflater
import android.view.View.OnClickListener
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSemanticPalette
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.item.BannerInlineListInAppNotificationViewHolder
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.legacy.ui.messagelist.item.FooterViewHolder
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction

private val mailboxDiffDispatcher = Dispatchers.Default.limitedParallelism(1)

private const val FOOTER_ID = 1L
private const val IN_APP_NOTIFICATION_BANNER_INLINE_LIST_ID = -1L

private val NO_CHANGES = BooleanArray(0)
private const val TYPE_MESSAGE = 0
private const val TYPE_FOOTER = 1
private const val TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST = 2

@Suppress("LongParameterList")
class MessageListAdapter internal constructor(
    private val layoutInflater: LayoutInflater,
    private val listItemListener: MessageListItemActionListener,
    private val appearance: () -> MessageListPreferences,
    private val contactsPictureLoader: ContactPictureLoader,
    private val formatDate: (Long) -> String,
) : RecyclerView.Adapter<ViewHolder>() {

    private var rows: List<MessageListViewItem> = emptyList()
    private var footer: MessageListViewItem.Footer? = null
    // At most two exact reader keys in an immutable publication. No mailbox-sized
    // reference map, and no use of these presentation results for mutation proof.
    private var activeIndex = Int.MIN_VALUE
    private var recentReference: MessageReference? = null
    private var recentIndex = -1
    private var messagePositions = InboxRowIndex.EMPTY
    private var submission = 0L
    internal var committedThreading: Boolean? = null
        private set
    internal var groupingGeneration = 0L
        private set
    internal var selectionRevision = 0L
        private set
    private var paletteContext: Context? = null
    private var palette: NativeSemanticPalette? = null

    private var darkPalette = false

    internal fun bindWindowPalette(context: Context, colors: NativeSemanticPalette, dark: Boolean = context.nativeThemeIsDark()) {
        val previous = palette
        if (context === paletteContext && darkPalette == dark && previous != null && previous.sameRowColors(colors)) return
        paletteContext = context
        palette = colors
        darkPalette = dark
        if (previous != null) notifyItemRangeChanged(0, rows.size)
    }

    // A resumed window can resolve an equal palette into a new SDK snapshot. Keep visible holders untouched.
    private fun NativeSemanticPalette.sameRowColors(other: NativeSemanticPalette) =
        primary == other.primary && primaryContainer == other.primaryContainer && onPrimaryContainer == other.onPrimaryContainer &&
            secondaryContainer == other.secondaryContainer && onSecondaryContainer == other.onSecondaryContainer &&
            surfaceVariant == other.surfaceVariant && surfaceContainerHigh == other.surfaceContainerHigh &&
            onSurface == other.onSurface && onSurfaceVariant == other.onSurfaceVariant

    internal fun clearWindowPalette() {
        paletteContext = null
        palette = null
    }

    private fun colorsFor(context: Context): NativeSemanticPalette =
        if (context === paletteContext) checkNotNull(palette) else context.nativeSemanticPalette()


    val viewItems: List<MessageListViewItem>
        get() = footer?.let { rows + it } ?: rows

    /** The mailbox publishes immutable lists. The worker sees only positions and comparison results. */
    internal suspend fun submitMessages(
        next: List<MessageListViewItem>,
        dispatcher: CoroutineDispatcher = mailboxDiffDispatcher,
        threaded: Boolean = appearance().groupConversations,
        hasUnsyncedFolders: Boolean = false,
    ): Boolean {
        val ticket = ++submission
        val change = plan(next)
        val diff = if (change.needsDiff) withContext(dispatcher) { change.calculate(coroutineContext) } else null
        if (ticket != submission) return false
        val groupingChanged = committedThreading?.let { it != threaded } == true
        // A previously selected individual message might now represent an entire thread.
        if (groupingChanged) groupingGeneration++
        val previousGrouping = committedThreading ?: threaded
        committedThreading = threaded
        applyRows(next, change, diff, previousGrouping)
        if (stateRestorationPolicy == StateRestorationPolicy.PREVENT &&
            (messagePositions.size > 0 || !hasUnsyncedFolders)
        ) {
            stateRestorationPolicy = StateRestorationPolicy.ALLOW
        }
        if (groupingChanged) notifyItemRangeChanged(0, next.size)
        return true
    }

    private fun plan(next: List<MessageListViewItem>): MessageListChange {
        var changed = NO_CHANGES
        if (rows.size == next.size && messagePositions.unambiguous) {
            // An aligned publication reuses the Rust row index and has an implicit identity mapping.
            var aligned = true
            var replacements: IntArray? = null
            var stableCounts = true
            val grouped = committedThreading == true
            val oldRows = rows.iterator()
            for ((index, row) in next.withIndex()) {
                val before = oldRows.next()
                if (before == row) continue
                if (before.viewType != row.viewType || before.viewId != row.viewId) {
                    aligned = false
                    break
                }
                if (changed.isEmpty()) changed = BooleanArray(next.size)
                changed[index] = true
                if (row is MessageListItem) {
                    val old = before as MessageListItem
                    if (!sameIdentity(old, row)) {
                        if (replacements == null) replacements = IntArray(next.size) { it }
                        replacements[index] = -1
                    }
                    if (grouped && old.threadCount != row.threadCount) stableCounts = false
                }
            }
            if (aligned) return MessageListChange(
                rows.size, replacements, changed, messagePositions, keepsMembership = replacements == null && stableCounts,
            )
        }
        if (changed.isEmpty()) changed = BooleanArray(next.size)
        val previous = IntArray(next.size)
        val positions = messagePositions.next(next, previous)
        var sameOrder = rows.size == next.size
        for ((index, row) in next.withIndex()) {
            val oldIndex = previous[index]
            changed[index] = oldIndex < 0 || rows[oldIndex] != row
            if (changed[index] && oldIndex >= 0 && row is MessageListItem &&
                !sameIdentity(getItem(oldIndex), row)) {
                previous[index] = -1
            }
            if (previous[index] != index) sameOrder = false
        }
        return MessageListChange(rows.size, previous.takeUnless { sameOrder }, changed, positions)
    }

    private fun applyRows(
        next: List<MessageListViewItem>, change: MessageListChange, diff: DiffUtil.DiffResult?, previousGrouping: Boolean,
    ) {
        val oldSize = rows.size
        selectionRevision++
        rows = next
        activeIndex = Int.MIN_VALUE
        recentReference = null
        messagePositions = change.positions
        if (selected.isNotEmpty() && (!change.keepsMembership || previousGrouping != committedThreading)) {
            // DiffUtil has already matched the complete live identity, including UIDVALIDITY and grouped root.
            membership = InboxSelection.membership(
                InboxSelection.Change.Keep, committedThreading == true, previousGrouping, selected,
            ) { id ->
                val position = change.positions.position(id)
                if (position >= 0 && change.hasPrevious(position)) getItem(position) else null
            }
        }
        when {
            change.sameOrder -> change.dispatchChangedRows(this)
            oldSize == 0 -> notifyItemRangeInserted(0, next.size)
            next.isEmpty() -> notifyItemRangeRemoved(0, oldSize)
            else -> checkNotNull(diff).dispatchUpdatesTo(this)
        }
    }

    internal fun updateFooter(text: String?) {
        val next = text?.takeIf { it.isNotEmpty() }?.let { MessageListViewItem.Footer(it) }
        val old = footer
        if (old == next) return
        footer = next
        when {
            old == null -> notifyItemInserted(rows.size)
            next == null -> notifyItemRemoved(rows.size)
            else -> notifyItemChanged(rows.size)
        }
    }

    private fun rowAt(position: Int): MessageListViewItem =
        if (position == rows.size) checkNotNull(footer) else rows[position]

    var activeMessage: MessageReference? = null
        set(value) {
            if (value == field) return

            val oldPosition = getPosition(field)
            val newPosition = getPosition(value)
            val publication = rows
            field = value
            activeIndex = newPosition ?: -1

            oldPosition?.let { position -> notifyItemChanged(position) }
            if (field == value) {
                val current = if (publication === rows) newPosition else getPosition(value)
                current?.let { notifyItemChanged(it) }
            }
        }

    private var membership = InboxSelection.Membership()
    val selected: Set<Long> get() = membership.ids
    val selectedCount: Int get() = membership.messageCount
    internal val selectableRowCount: Int get() = messagePositions.size

    val selectedMessages: List<MessageListItem>
        get() = selected.mapNotNull(::getItemById)

    private fun publishSelection(next: InboxSelection.Membership) {
        val previous = selected
        selectionRevision++
        membership = next
        for (id in previous) if (id !in selected) notifySelectionChanged(id)
        for (id in selected) if (id !in previous) notifySelectionChanged(id)
    }

    private fun notifySelectionChanged(id: Long) {
        val position = messagePositions.position(id)
        if (position >= 0) notifyItemChanged(position)
    }

    private val footerClickListener = OnClickListener {
        listItemListener.onFooterClicked()
    }

    init {
        setHasStableIds(true)
        // A banner or footer may arrive before the first mailbox query completes.
        stateRestorationPolicy = StateRestorationPolicy.PREVENT
    }

    override fun getItemCount(): Int = rows.size + if (footer == null) 0 else 1

    override fun getItemId(position: Int): Long {
        return rowAt(position).viewId
    }

    override fun getItemViewType(position: Int): Int {
        return rowAt(position).viewType
    }

    fun refreshRowAppearance() {
        notifyItemRangeChanged(0, itemCount)
    }

    private fun getItem(position: Int): MessageListItem = rowAt(position) as MessageListItem

    fun getItemById(uniqueId: Long): MessageListItem? {
        val position = messagePositions.position(uniqueId)
        return if (position >= 0) getItem(position) else null
    }

    fun getItem(messageReference: MessageReference): MessageListItem? {
        return getPosition(messageReference)?.let(::getItem)
    }

    internal fun currentItem(bound: MessageListItem): MessageListItem? = getPosition(bound)?.let(::getItem)

    fun getPosition(messageListItem: MessageListItem): Int? {
        val position = messagePositions.position(messageListItem.uniqueId)
        return if (position >= 0 && sameIdentity(getItem(position), messageListItem)) position else null
    }

    private fun sameIdentity(current: MessageListItem, item: MessageListItem): Boolean =
        current.sameActionIdentity(item, committedThreading == true)

    internal fun getPosition(messageReference: MessageReference?): Int? {
        if (messageReference == null) return null
        val active = messageReference == activeMessage
        if (active && activeIndex != Int.MIN_VALUE) return activeIndex.takeIf { it >= 0 }
        if (messageReference == recentReference) return recentIndex.takeIf { it >= 0 }
        val index = rows.indexOfFirst { viewItem ->
            viewItem is MessageListItem && messageReference.equals(viewItem.account.id, viewItem.folderId, viewItem.messageUid)
        }
        if (active) activeIndex = index else {
            recentReference = messageReference
            recentIndex = index
        }
        return index.takeIf { it >= 0 }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return when (viewType) {
            TYPE_MESSAGE -> createNativeMessageViewHolder(parent)

            TYPE_FOOTER -> FooterViewHolder.create(layoutInflater, parent, footerClickListener)

            TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST ->
                BannerInlineListInAppNotificationViewHolder(
                    view = FrameLayout(parent.context),
                    eventFilter = listItemListener::filterInAppNotificationEvents,
                    onNotificationActionClick = listItemListener::onNotificationActionClicked,
                )

            else -> error("Unsupported type: $viewType")
        }
    }

    private fun createNativeMessageViewHolder(parent: ViewGroup): NativeMessageViewHolder =
        NativeMessageViewHolder.create(
            context = parent.context,
            contactsPictureLoader = contactsPictureLoader,
            onClick = { listItemListener.onMessageClicked(it) },
            onLongClick = { listItemListener.onToggleMessageSelection(it) },
            onFavouriteClick = listItemListener::onSetMessageStarred,
            onAvatarClick = { listItemListener.onToggleMessageSelection(it) },
            appearance = appearance,
            resolveColors = ::colorsFor,
            groupingGeneration = { groupingGeneration },
            onRowDown = listItemListener::onMessageRowDown,
            onRowUp = listItemListener::onMessageRowUp,
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        when (val viewType = getItemViewType(position)) {
            TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST ->
                (holder as BannerInlineListInAppNotificationViewHolder).bind()

            TYPE_MESSAGE -> {
                val messageListItem = getItem(position)
                (holder as NativeMessageViewHolder).bind(
                    item = messageListItem,
                    formattedReceivedAt = formatDate(messageListItem.messageDate),
                    isActive = isActiveMessage(messageListItem),
                    isSelected = isSelected(messageListItem),
                )
            }

            TYPE_FOOTER -> {
                val footerViewHolder = holder as FooterViewHolder
                val footer = rowAt(position) as MessageListViewItem.Footer
                footerViewHolder.bind(footer.text)
            }

            else -> {
                error("Unsupported type: $viewType")
            }
        }
    }

    override fun onViewDetachedFromWindow(holder: ViewHolder) {
        if (holder is NativeMessageViewHolder) holder.retirePress()
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        if (holder is NativeMessageViewHolder) holder.recycle()
        super.onViewRecycled(holder)
    }

    private fun isActiveMessage(item: MessageListItem): Boolean {
        val activeMessage = this.activeMessage ?: return false

        return item.account.id == activeMessage.accountId &&
            item.folderId == activeMessage.folderId &&
            item.messageUid == activeMessage.uid
    }

    fun isSelected(item: MessageListItem): Boolean {
        return item.uniqueId in selected
    }

    fun toggleSelection(item: MessageListItem) = changeSelection(InboxSelection.Change.Toggle, item)

    fun selectMessage(item: MessageListItem) = changeSelection(InboxSelection.Change.Add, item)

    fun deselectMessage(item: MessageListItem) = changeSelection(InboxSelection.Change.Remove, item)

    private fun changeSelection(change: InboxSelection.Change, target: MessageListItem) {
        if (getPosition(target) == null) return
        val grouped = committedThreading == true
        publishSelection(InboxSelection.membership(change, grouped, grouped, selected, target.uniqueId, find = ::getItemById))
    }

    fun selectAll() = publishSelection(selectionOf(messagePositions.idsForSelection(rows)))

    internal fun selectionOf(ids: Set<Long>): InboxSelection.Membership {
        val grouped = committedThreading == true
        return InboxSelection.membership(
            InboxSelection.Change.All, grouped, grouped, ids, find = ::getItemById,
        )
    }

    fun clearSelected() = publishSelection(InboxSelection.Membership())

    internal fun captureSelection(): MessageListSelection? {
        val threaded = committedThreading ?: return null
        return MessageListSelection.capture(selectedMessages, threaded)
    }

    internal fun restoreSelection(snapshot: MessageListSelection) {
        val grouped = committedThreading
        val saved = snapshot.readRows()
        if (grouped == null || saved == null) {
            clearSelected()
            return
        }
        publishSelection(InboxSelection.membership(
            InboxSelection.Change.Restore, grouped, saved.grouped, saved = saved,
            find = ::getItemById,
        ))
    }
}

private class MessageListChange(
    private val oldSize: Int,
    private val previous: IntArray?,
    private val changed: BooleanArray,
    val positions: InboxRowIndex,
    val keepsMembership: Boolean = false,
) {
    val sameOrder: Boolean get() = previous == null
    val needsDiff: Boolean get() = !sameOrder && oldSize != 0 && changed.isNotEmpty()

    fun calculate(context: CoroutineContext): DiffUtil.DiffResult {
        val previous = checkNotNull(previous)
        return DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            private var comparisons = 0
            override fun getOldListSize(): Int = oldSize
            override fun getNewListSize(): Int = previous.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (comparisons++ % 256 == 0) context.ensureActive()
                return previous[newItemPosition] == oldItemPosition
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = !changed[newItemPosition]
        })
    }

    fun hasPrevious(position: Int): Boolean = previous == null || previous[position] >= 0

    fun dispatchChangedRows(adapter: MessageListAdapter) {
        var index = 0
        while (index < changed.size) {
            if (!changed[index]) {
                index++
            } else {
                val start = index++
                while (index < changed.size && changed[index]) index++
                adapter.notifyItemRangeChanged(start, index - start)
            }
        }
    }
}

interface MessageListItemActionListener {
    fun onMessageRowDown(item: MessageListItem): (() -> Unit)? = null
    fun onMessageRowUp(cancelPress: () -> Unit) = Unit
    fun onMessageClicked(messageListItem: MessageListItem)
    fun onToggleMessageSelection(item: MessageListItem)
    fun onSetMessageStarred(item: MessageListItem, starred: Boolean)
    fun onFooterClicked()
    fun filterInAppNotificationEvents(notification: InAppNotification): Boolean
    fun onNotificationActionClicked(action: NotificationAction)
}

sealed interface MessageListViewItem {
    data object InAppNotificationBannerList : MessageListViewItem
    data class Footer(val text: String) : MessageListViewItem
}

internal val MessageListViewItem.viewId: Long get() = when (this) {
    is MessageListItem -> uniqueId
    is MessageListViewItem.Footer -> FOOTER_ID
    MessageListViewItem.InAppNotificationBannerList -> IN_APP_NOTIFICATION_BANNER_INLINE_LIST_ID
}

internal val MessageListViewItem.viewType: Int get() = when (this) {
    is MessageListItem -> TYPE_MESSAGE
    is MessageListViewItem.Footer -> TYPE_FOOTER
    MessageListViewItem.InAppNotificationBannerList -> TYPE_IN_APP_NOTIFICATION_BANNER_INLINE_LIST
}
