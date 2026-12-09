package app.smallthings.email.legacy.ui.settings.notificationactions

import app.smallthings.email.core.preference.notification.NOTIFICATION_PREFERENCE_MAX_MESSAGE_ACTIONS_SHOWN
import app.smallthings.email.legacy.notification.NotificationAction

internal class NotificationActionsReorderController(
    initialActions: List<NotificationAction>,
    initialCutoff: Int,
    private val onStateChanged: (List<NotificationAction>, Int) -> Unit,
) {
    private val renderedItemsState = mutableListOf<NotificationListItem>()
    private var cutoffIndexState = 0

    var draggedKey: String? = null
        private set

    private var dragDidMove = false

    val items: List<NotificationListItem>
        get() = renderedItemsState

    val cutoffIndex: Int
        get() = cutoffIndexState

    init {
        setState(initialActions = initialActions, initialCutoff = initialCutoff)
    }

    fun setState(
        initialActions: List<NotificationAction>,
        initialCutoff: Int,
    ) {
        renderedItemsState.clear()
        renderedItemsState.addAll(buildRenderedItems(actions = initialActions, cutoff = initialCutoff))
        cutoffIndexState = renderedItemsState.indexOfFirst { it is NotificationListItem.Cutoff }
        draggedKey = null
        dragDidMove = false
    }

    fun startDrag(itemKey: String) {
        draggedKey = itemKey
        dragDidMove = false
    }

    /** Applies RecyclerView's drag target while preserving the existing cutoff constraints. */
    fun moveDraggedTo(toIndex: Int): Boolean {
        val key = draggedKey ?: return false
        val fromIndex = renderedItemsState.indexOfFirst { it.key == key }
        val moved = moveRenderedItem(from = fromIndex, to = toIndex)
        if (moved) dragDidMove = true
        return moved
    }

    fun endDrag() {
        val shouldNotify = dragDidMove

        draggedKey = null
        dragDidMove = false

        if (!shouldNotify) return

        notifyStateChanged()
    }

    fun moveByStep(itemKey: String, delta: Int): Boolean {
        val from = renderedItemsState.indexOfFirst { it.key == itemKey }
        val to = from + delta
        val didMove = from != -1 && moveRenderedItem(from = from, to = to)
        if (didMove) {
            notifyStateChanged()
        }
        return didMove
    }

    fun canMove(itemKey: String, delta: Int): Boolean {
        val from = renderedItemsState.indexOfFirst { it.key == itemKey }
        if (from == -1) return false

        val to = from + delta
        val maxPos = NOTIFICATION_PREFERENCE_MAX_MESSAGE_ACTIONS_SHOWN
            .coerceAtMost(renderedItemsState.lastIndex)

        // Don't allow the divider to be dragged to more than the max position
        return from in renderedItemsState.indices &&
            to in renderedItemsState.indices &&
            from != to &&
            !(from == cutoffIndexState && to > maxPos)
    }

    private fun moveRenderedItem(from: Int, to: Int): Boolean {
        val maxPos = NOTIFICATION_PREFERENCE_MAX_MESSAGE_ACTIONS_SHOWN
            .coerceAtMost(renderedItemsState.lastIndex)
        val invalidIndices = from !in renderedItemsState.indices || to !in renderedItemsState.indices || from == to
        val dividerPastMax = from == cutoffIndexState && to > maxPos
        if (invalidIndices || dividerPastMax) return false

        val previousCutoff = cutoffIndexState
        val crossedCutoffUpward = previousCutoff in to..<from
        val previousLastAboveKey = renderedItemsState
            .getOrNull(previousCutoff - 1)
            ?.key

        renderedItemsState.add(to, renderedItemsState.removeAt(from))
        cutoffIndexState = renderedItemsState.indexOfFirst { it is NotificationListItem.Cutoff }

        if (crossedCutoffUpward && cutoffIndexState > maxPos && previousLastAboveKey != null) {
            val previousLastAboveIndex = renderedItemsState.indexOfFirst { it.key == previousLastAboveKey }
            if (previousLastAboveIndex in 0 until cutoffIndexState) {
                val kickedItem = renderedItemsState.removeAt(previousLastAboveIndex)
                cutoffIndexState -= 1
                renderedItemsState.add(cutoffIndexState + 1, kickedItem)
            }
        }
        if (cutoffIndexState > maxPos) {
            renderedItemsState.add(maxPos, renderedItemsState.removeAt(cutoffIndexState))
            cutoffIndexState = maxPos
        }

        return true
    }

    private fun buildRenderedItems(
        actions: List<NotificationAction>,
        cutoff: Int,
    ): List<NotificationListItem> {
        val clampedCutoff = cutoff.coerceIn(0, actions.size)
        return buildList {
            actions.forEachIndexed { index, action ->
                if (index == clampedCutoff) add(NotificationListItem.Cutoff)
                add(NotificationListItem.Action(action = action))
            }
            if (clampedCutoff == actions.size) {
                add(NotificationListItem.Cutoff)
            }
        }
    }

    private fun notifyStateChanged() {
        val actions = renderedItemsState
            .filterIsInstance<NotificationListItem.Action>()
            .map { it.action }
        onStateChanged(actions, cutoffIndexState)
    }
}
