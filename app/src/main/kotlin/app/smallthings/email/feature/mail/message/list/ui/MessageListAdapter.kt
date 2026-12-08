package app.smallthings.email.legacy.ui.messagelist

import android.content.Context
import android.view.LayoutInflater
import android.view.View.OnClickListener
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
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
import app.smallthings.email.legacy.ui.messagelist.item.MessageListViewHolder
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction

private val mailboxDiffDispatcher = Dispatchers.Default.limitedParallelism(1)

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

    private var rows: List<MessageListViewItem> = emptyList()
    private var footer: MessageListViewItem.Footer? = null
    private var messagePositions = InboxRowIndex.EMPTY
    private var submission = 0L
    internal var committedThreading: Boolean? = null
        private set
    internal var groupingGeneration = 0L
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
        threaded: Boolean = appearance().showingThreadedList,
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
        if (groupingChanged) notifyItemRangeChanged(0, next.size)
        return true
    }

    private fun plan(next: List<MessageListViewItem>): MessageListChange {
        val same = BooleanArray(next.size)
        if (rows.size == next.size && messagePositions.unambiguous) {
            // An aligned publication reuses the Rust row index and has an implicit identity mapping.
            var aligned = true
            var replacements: IntArray? = null
            var stableCounts = true
            val grouped = committedThreading == true
            val oldRows = rows.iterator()
            for ((index, row) in next.withIndex()) {
                val before = oldRows.next()
                same[index] = before == row
                if (same[index]) continue
                if (before.viewType != row.viewType || before.viewId != row.viewId) {
                    aligned = false
                    break
                }
                if (row is MessageListViewItem.Message) {
                    val old = (before as MessageListViewItem.Message).item
                    if (!sameIdentity(old, row.item)) {
                        if (replacements == null) replacements = IntArray(next.size) { it }
                        replacements[index] = -1
                    }
                    if (grouped && old.threadCount != row.item.threadCount) stableCounts = false
                }
            }
            if (aligned) return MessageListChange(
                rows.size, replacements, same, messagePositions, keepsMembership = replacements == null && stableCounts,
            )
        }
        val previous = IntArray(next.size)
        val positions = messagePositions.next(next, previous)
        var sameOrder = rows.size == next.size
        for ((index, row) in next.withIndex()) {
            val oldIndex = previous[index]
            same[index] = oldIndex >= 0 && rows[oldIndex] == row
            if (!same[index] && oldIndex >= 0 && row is MessageListViewItem.Message &&
                !sameIdentity(getItem(oldIndex), row.item)) {
                previous[index] = -1
            }
            if (previous[index] != index) sameOrder = false
        }
        return MessageListChange(rows.size, previous.takeUnless { sameOrder }, same, positions)
    }

    private fun applyRows(
        next: List<MessageListViewItem>, change: MessageListChange, diff: DiffUtil.DiffResult?, previousGrouping: Boolean,
    ) {
        val oldSize = rows.size
        rows = next
        messagePositions = change.positions
        if (selected.isNotEmpty() && (!change.keepsMembership || previousGrouping != committedThreading)) {
            // DiffUtil has already matched the complete live identity, including UIDVALIDITY and grouped root.
            membership = InboxSelection.membership(
                InboxSelection.Change.Keep, committedThreading == true, previousGrouping, selected, selected,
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

            field = value

            oldPosition?.let { position -> notifyItemChanged(position) }
            newPosition?.let { position -> notifyItemChanged(position) }
        }

    private var membership = InboxSelection.Membership()
    val selected: Set<Long> get() = membership.ids
    val selectedCount: Int get() = membership.messageCount
    internal val selectableRowCount: Int get() = messagePositions.size

    val selectedMessages: List<MessageListItem>
        get() = selected.mapNotNull(::getItemById)

    private fun publishSelection(next: InboxSelection.Membership) {
        val previous = selected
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

    private val isInAppNotificationEnabled: Boolean
        get() = featureFlagProvider
            .provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS) == FeatureFlagResult.Enabled

    init {
        setHasStableIds(true)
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

    private fun getItem(position: Int): MessageListItem = (rowAt(position) as MessageListViewItem.Message).item

    fun getItemById(uniqueId: Long): MessageListItem? {
        val position = messagePositions.position(uniqueId)
        return if (position >= 0) getItem(position) else null
    }

    fun getItem(messageReference: MessageReference): MessageListItem? {
        return getPosition(messageReference)?.let(::getItem)
    }

    fun getPosition(messageListItem: MessageListItem): Int? {
        val position = messagePositions.position(messageListItem.uniqueId)
        return if (position >= 0 && sameIdentity(getItem(position), messageListItem)) position else null
    }

    private fun sameIdentity(current: MessageListItem, item: MessageListItem): Boolean =
        current.sameActionIdentity(item, committedThreading == true)

    internal fun getPosition(messageReference: MessageReference?): Int? {
        if (messageReference == null) return null

        return rows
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
            resolveColors = ::colorsFor,
            groupingGeneration = { groupingGeneration },
            onRowDown = listItemListener::onMessageRowDown,
            onRowUp = listItemListener::onMessageRowUp,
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
                val footer = rowAt(position) as MessageListViewItem.Footer
                footerViewHolder.bind(footer.text)
            }

            else -> {
                error("Unsupported type: $viewType")
            }
        }
    }

    override fun onViewDetachedFromWindow(holder: MessageListViewHolder) {
        if (holder is NativeMessageViewHolder) holder.retirePress()
        super.onViewDetachedFromWindow(holder)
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

    fun toggleSelection(item: MessageListItem) = changeSelection(InboxSelection.Change.Toggle, item)

    fun selectMessage(item: MessageListItem) = changeSelection(InboxSelection.Change.Add, item)

    fun deselectMessage(item: MessageListItem) = changeSelection(InboxSelection.Change.Remove, item)

    private fun changeSelection(change: InboxSelection.Change, target: MessageListItem) {
        if (getPosition(target) == null) return
        val id = target.uniqueId
        val candidates = if (id in selected) selected else selected + id
        val grouped = committedThreading == true
        publishSelection(InboxSelection.membership(change, grouped, grouped, candidates, selected, id, find = ::getItemById))
    }

    fun selectAll() {
        val grouped = committedThreading == true
        publishSelection(InboxSelection.membership(
            InboxSelection.Change.All, grouped, grouped, messagePositions.idsForSelection(rows), selected, find = ::getItemById,
        ))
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
            InboxSelection.Change.Restore, grouped, saved.grouped, saved.ids.asList(), emptySet(), saved = saved,
            find = ::getItemById,
        ))
    }
}

private class MessageListChange(
    private val oldSize: Int,
    private val previous: IntArray?,
    private val same: BooleanArray,
    val positions: InboxRowIndex,
    val keepsMembership: Boolean = false,
) {
    val sameOrder: Boolean get() = previous == null
    val needsDiff: Boolean get() = !sameOrder && oldSize != 0 && same.isNotEmpty()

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
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = same[newItemPosition]
        })
    }

    fun hasPrevious(position: Int): Boolean = previous == null || previous[position] >= 0

    fun dispatchChangedRows(adapter: MessageListAdapter) {
        var index = 0
        while (index < same.size) {
            if (same[index]) {
                index++
            } else {
                val start = index++
                while (index < same.size && !same[index]) index++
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
