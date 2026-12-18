package app.smallthings.email.legacy.ui.settings.notificationactions

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.notification.NotificationAction

/** Android retains native views and gesture ownership; the portable editor owns row ordering. */
internal class NotificationActionsReorderController(
    initialActions: List<NotificationAction>,
    initialCutoff: Int,
    private val onStateChanged: (List<NotificationAction>, Int) -> Unit,
) {
    private var state = 0
    private var rendered = emptyList<NotificationListItem>()
    val items: List<NotificationListItem> get() = rendered
    val cutoffIndex: Int get() = rendered.indexOf(NotificationListItem.Cutoff)
    val draggedKey: String? get() = when (val id = (state ushr ROW_BITS) and 7) {
        NO_DRAG -> null
        else -> projected[id].key
    }

    init { setState(initialActions, initialCutoff) }

    fun setState(initialActions: List<NotificationAction>, initialCutoff: Int) {
        require(initialActions.size == ROW_COUNT - 1)
        var order = 0
        initialActions.forEachIndexed { index, action -> order = order or (action.nativeId shl (3 * index)) }
        check(apply(NotificationOrderNative.orderV1(order, OPEN, 0, initialCutoff)))
    }

    fun selectDrag(itemKey: String?) {
        val row = if (itemKey == null) NO_DRAG else keys[itemKey] ?: return
        apply(NotificationOrderNative.orderV1(state, SELECT, row, 0))
    }

    fun moveDraggedTo(toIndex: Int): Boolean = apply(NotificationOrderNative.orderV1(state, MOVE, 0, toIndex))

    fun moveByStep(itemKey: String, delta: Int): Boolean =
        keys[itemKey]?.let { apply(NotificationOrderNative.orderV1(state, STEP, it, delta)) } ?: false

    fun canMove(itemKey: String, delta: Int): Boolean =
        keys[itemKey]?.let { NotificationOrderNative.orderV1(state, CAN_STEP, it, delta) == 1 } ?: false

    private fun apply(receipt: Int): Boolean {
        if (receipt == 0) return false
        val next = receipt and (COMMIT - 1)
        if ((state and ROW_MASK) != (next and ROW_MASK) || rendered.isEmpty()) {
            rendered = List(ROW_COUNT) { index -> projected[(next ushr (3 * index)) and 7] }
        }
        state = next
        if (receipt and COMMIT != 0) {
            onStateChanged(rendered.mapNotNull { (it as? NotificationListItem.Action)?.action }, cutoffIndex)
        }
        return true
    }

    private companion object {
        const val ROW_COUNT = 7
        const val ROW_BITS = ROW_COUNT * 3
        const val ROW_MASK = (1 shl ROW_BITS) - 1
        const val NO_DRAG = 7
        const val COMMIT = 1 shl (ROW_BITS + 4)
        const val OPEN = 0
        const val SELECT = 1
        const val MOVE = 2
        const val STEP = 3
        const val CAN_STEP = 4
        val projected = List<NotificationListItem>(ROW_COUNT) { id ->
            if (id == 0) NotificationListItem.Cutoff else NotificationListItem.Action(NotificationAction.fromNative(id))
        }

        val keys = projected.withIndex().associate { (id, item) -> item.key to id }
    }
}

private object NotificationOrderNative {
    init { MailNativeLibrary.load() }
    @JvmStatic external fun orderV1(state: Int, operation: Int, row: Int, value: Int): Int
}
