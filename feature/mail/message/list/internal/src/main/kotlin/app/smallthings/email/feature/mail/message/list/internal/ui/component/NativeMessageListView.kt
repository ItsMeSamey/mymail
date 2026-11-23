package app.smallthings.email.feature.mail.message.list.internal.ui.component

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.ui.component.ScrollEvent
import app.smallthings.email.feature.mail.message.list.ui.event.MessageItemEvent
import app.smallthings.email.feature.mail.message.list.ui.event.MessageListEvent
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListState
import app.smallthings.email.feature.mail.message.list.ui.state.PaginationUi
import app.smallthings.email.feature.mail.message.list.R as ApiR

/** Retains list position and lets DiffUtil rebind only rows whose state actually changed. */
internal class NativeMessageListView(
    context: Context,
    private val dispatch: (MessageListEvent) -> Unit,
) : SwipeRefreshLayout(context) {
    private val layout = LinearLayoutManager(context)
    private val messages = MessageAdapter()
    private val recycler = RecyclerView(context).apply {
        id = R.id.native_message_list_recycler
        layoutManager = layout
        adapter = messages
        clipToPadding = false
        setPadding(0, 0, 0, context.listDp(24))
    }
    private var state: MessageListState? = null
    private var restoredActive = false
    private var requestedPage: Pair<Int, String?>? = null

    init {
        addView(recycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnRefreshListener { dispatch(MessageListEvent.Refresh) }
        setColorSchemeColors(context.listPalette().accent)
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = checkPagination()
        })
        ItemTouchHelper(SwipeCallback()).attachToRecyclerView(recycler)
    }

    fun render(next: MessageListState) {
        val previous = state
        if (previous?.metadata?.folder?.id != next.metadata.folder?.id) {
            restoredActive = false
            requestedPage = null
        }
        if (next.metadata.paging.phase == PaginationUi.Phase.Loading) requestedPage = null
        state = next
        isRefreshing = (next as? MessageListState.LoadingMessages)?.isPullToRefresh == true
        val rows = buildList {
            val preferences = next.preferences
            if (preferences != null) {
                next.messages.forEach { message ->
                    add(Row.Message(message, preferences, next.metadata.showAccountIndicator, next.metadata.swipeActions[message.account.id]))
                }
            }
            if (next.metadata.footer.showFooter && next.metadata.footer.text.isNotBlank()) {
                add(Row.Footer(next.metadata.footer.text))
            }
        }
        messages.submitList(rows) {
            if (!restoredActive) {
                next.messages.firstOrNull { it.active }?.let { scroll(ScrollEvent.ScrollToMessage(it, false)) }
                restoredActive = next.messages.isNotEmpty()
            }
            checkPagination()
        }
    }

    fun scroll(event: ScrollEvent) {
        when (event) {
            is ScrollEvent.ScrollToMessage -> {
                val position = messages.currentList.indexOfFirst { it is Row.Message && it.message.id == event.message.id }
                if (position < 0) return
                if (position !in layout.findFirstVisibleItemPosition()..layout.findLastVisibleItemPosition()) {
                    if (event.animated) recycler.smoothScrollToPosition(position) else recycler.scrollToPosition(position)
                }
            }
        }
    }

    private fun checkPagination() {
        val current = state ?: return
        val paging = current.metadata.paging
        val total = messages.itemCount
        if (total <= paging.prefetchDistance || paging.phase == PaginationUi.Phase.Loading || paging.endReached) return
        val trigger = (total - 1 - paging.prefetchDistance).coerceAtLeast(0)
        val key = total to current.metadata.folder?.id
        if (layout.findLastVisibleItemPosition() >= trigger && requestedPage != key) {
            requestedPage = key
            dispatch(MessageListEvent.LoadNextPage)
        }
    }

    private sealed interface Row {
        data class Message(
            val message: MessageItemUi,
            val preferences: MessageListPreferences,
            val showAccountIndicator: Boolean,
            val swipeActions: SwipeActions?,
        ) : Row
        data class Footer(val text: String) : Row
    }

    private inner class MessageAdapter : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(old: Row, new: Row): Boolean = when {
            old is Row.Message && new is Row.Message -> old.message.id == new.message.id
            old is Row.Footer && new is Row.Footer -> true
            else -> false
        }
        override fun areContentsTheSame(old: Row, new: Row): Boolean = old == new
    }) {
        init { stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            holder.container.removeAllViews()
            holder.container.translationX = 0f
            when (row) {
                is Row.Footer -> holder.container.addView(
                    context.listButton(row.text) { dispatch(MessageListEvent.OnFooterClick) },
                    FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.listDp(64), Gravity.CENTER),
                )
                is Row.Message -> {
                    val message = row.message
                    val view = MessageListItem(
                        context, message, row.showAccountIndicator, row.preferences,
                        onClick = { dispatch(MessageItemEvent.OnMessageClick(message)) },
                        onLongClick = { dispatch(MessageItemEvent.ToggleSelectMessages(message)) },
                        onAvatarClick = { dispatch(MessageItemEvent.ToggleSelectMessages(message)) },
                        onFavouriteClick = { dispatch(MessageItemEvent.ToggleFavourite(message)) },
                    )
                    view.isFocusable = true
                    view.setOnFocusChangeListener { _, focused ->
                        dispatch(if (focused) MessageItemEvent.OnFocusEnter(message) else MessageItemEvent.OnFocusExit(message))
                    }
                    ViewCompat.setStateDescription(view, context.getString(message.stateDescription()))
                    listOfNotNull(row.swipeActions?.rightAction, row.swipeActions?.leftAction)
                        .filter { it.isEnabled }.distinct().forEach { action ->
                            ViewCompat.addAccessibilityAction(view, context.getString(action.label(message))) { _, _ ->
                                dispatch(MessageItemEvent.OnSwipeMessage(message, action))
                                true
                            }
                        }
                    holder.container.addView(view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            }
        }
    }

    private class Holder(val container: FrameLayout) : RecyclerView.ViewHolder(container)

    private inner class SwipeCallback : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START or ItemTouchHelper.END) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val swipeResources = NativeSwipeResources(context)
        override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
        override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val row = messages.currentList.getOrNull(viewHolder.bindingAdapterPosition) as? Row.Message ?: return 0
            var directions = 0
            if (row.swipeActions?.rightAction?.isEnabled == true) directions = directions or ItemTouchHelper.END
            if (row.swipeActions?.leftAction?.isEnabled == true) directions = directions or ItemTouchHelper.START
            return directions
        }
        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val position = viewHolder.bindingAdapterPosition
            val row = messages.currentList.getOrNull(position) as? Row.Message ?: return
            val action = if (direction == ItemTouchHelper.END) row.swipeActions?.rightAction else row.swipeActions?.leftAction
            if (action?.isEnabled == true) dispatch(MessageItemEvent.OnSwipeMessage(row.message, action))
            // Business state owns removal; reset the recycled view for toggles, cancelled moves, and failed requests.
            messages.notifyItemChanged(position)
        }
        override fun onChildDraw(
            c: Canvas, recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
            dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean,
        ) {
            val row = messages.currentList.getOrNull(viewHolder.bindingAdapterPosition) as? Row.Message
            if (row != null && dX != 0f) {
                val isEnd = (dX > 0) == (ViewCompat.getLayoutDirection(recyclerView) != ViewCompat.LAYOUT_DIRECTION_RTL)
                val action = if (isEnd) row.swipeActions?.rightAction else row.swipeActions?.leftAction
                if (action != null && action.isEnabled) {
                    val item = viewHolder.itemView
                    val palette = swipeResources.colors(action)
                    paint.color = palette.accent
                    c.drawRect(item.left.toFloat(), item.top.toFloat(), item.right.toFloat(), item.bottom.toFloat(), paint)
                    paint.color = palette.onAccent
                    paint.textSize = 14 * resources.displayMetrics.scaledDensity
                    paint.textAlign = if (dX > 0) Paint.Align.LEFT else Paint.Align.RIGHT
                    val icon = swipeResources.icon(action, row.message)
                    val iconSize = context.listDp(24)
                    val iconLeft = if (dX > 0) item.left + context.listDp(24) else item.right - context.listDp(48)
                    val iconTop = (item.top + item.bottom - iconSize) / 2
                    icon?.apply {
                        setTint(palette.onAccent)
                        setBounds(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
                        draw(c)
                    }
                    val inset = context.listDp(if (icon != null) 56 else 24)
                    val x = if (dX > 0) item.left + inset else item.right - inset
                    val y = (item.top + item.bottom) / 2f - (paint.ascent() + paint.descent()) / 2
                    c.drawText(context.getString(action.label(row.message)), x.toFloat(), y, paint)
                }
            }
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
        }
    }
}

private val SwipeAction.isEnabled: Boolean get() = this != SwipeAction.None && this != SwipeAction.ArchiveDisabled

private fun SwipeAction.label(message: MessageItemUi): Int = when (this) {
    SwipeAction.None, SwipeAction.ArchiveDisabled -> ApiR.string.swipe_action_change_swipe_gestures
    SwipeAction.ToggleSelection -> if (message.selected) ApiR.string.swipe_action_deselect else ApiR.string.swipe_action_select
    SwipeAction.ToggleRead -> if (message.state == MessageItemUi.State.Read) ApiR.string.swipe_action_mark_as_unread else ApiR.string.swipe_action_mark_as_read
    SwipeAction.ToggleStar -> if (message.starred) ApiR.string.swipe_action_remove_star else ApiR.string.swipe_action_add_star
    SwipeAction.Archive -> ApiR.string.swipe_action_archive
    SwipeAction.ArchiveSetupArchiveFolder -> ApiR.string.swipe_action_archive_folder_not_set
    SwipeAction.Delete -> ApiR.string.swipe_action_delete
    SwipeAction.Spam -> ApiR.string.swipe_action_spam
    SwipeAction.Move -> ApiR.string.swipe_action_move
}

private fun MessageItemUi.stateDescription(): Int = when (state) {
    MessageItemUi.State.New -> when { active -> R.string.message_list_state_active_new_message_description; selected -> R.string.message_list_state_selected_new_message_description; else -> R.string.message_list_state_new_message_description }
    MessageItemUi.State.Read -> when { active -> R.string.message_list_state_active_read_message_description; selected -> R.string.message_list_state_selected_read_message_description; else -> R.string.message_list_state_read_message_description }
    MessageItemUi.State.Unread -> when { active -> R.string.message_list_state_active_unread_message_description; selected -> R.string.message_list_state_selected_unread_message_description; else -> R.string.message_list_state_unread_message_description }
}
