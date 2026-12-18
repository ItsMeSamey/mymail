package app.smallthings.email.core.common.action

import app.smallthings.email.backend.MailNativeLibrary

enum class SwipeAction {
    None, ToggleSelection, ToggleRead, ToggleStar, Archive, ArchiveDisabled,
    ArchiveSetupArchiveFolder, Delete, Spam, Move,
}

data class SwipeActions(
    val leftAction: SwipeAction,
    val rightAction: SwipeAction,
)

/** Bind by the retained settings names once. No strings or allocations per frame. */
internal object SwipePolicy {
    private external fun decode(value: String, storage: Boolean): Int
    private external fun choice(id: Int): String?
    private external fun effect(id: Int, outbox: Boolean, archived: Boolean): Int
    private external fun resolve(left: Int, right: Int, pop3: Boolean, folder: Boolean, setup: Boolean): Int
    private external fun project(
        start: Int, live: Int, read: Boolean, starred: Boolean, nowRead: Boolean, nowStarred: Boolean, selected: Boolean,
        displacement: Float, threshold: Float,
    ): Int

    init { MailNativeLibrary.load() }
    private val ids = IntArray(SwipeAction.entries.size) { decode(SwipeAction.entries[it].name, true) }
    private val byId = SwipeAction.entries.sortedBy { ids[it.ordinal] }.also { actions ->
        actions.forEachIndexed { index, action -> check(ids[action.ordinal] == index) }
    }

    fun selected(action: SwipeAction) = checkNotNull(choice(ids[action.ordinal]))
    fun parse(value: String) = byId.getOrNull(decode(value, false)) ?: throw AssertionError()

    const val NONE = 0
    const val TOGGLE_SELECTION = -1
    const val ARCHIVE_UNAVAILABLE = -2
    const val SETUP_ARCHIVE = -3

    fun effectFor(action: SwipeAction, outbox: Boolean, archived: Boolean) =
        effect(ids[action.ordinal], outbox, archived)

    fun bind(actions: SwipeActions, pop3: Boolean, folder: Boolean, setup: Boolean): SwipeActions {
        val pair = resolve(ids[actions.leftAction.ordinal], ids[actions.rightAction.ordinal], pop3, folder, setup)
        check(pair >= 0)
        return SwipeActions(byId[pair and 255], byId[pair ushr 8])
    }

    fun plan(
        start: SwipeAction, live: SwipeAction?, read: Boolean, starred: Boolean,
        nowRead: Boolean, nowStarred: Boolean, selected: Boolean, displacement: Float, threshold: Float,
    ) = Plan(project(
        ids[start.ordinal], live?.let { ids[it.ordinal] } ?: -1, read, starred, nowRead, nowStarred, selected,
        displacement, threshold,
    ))

    @JvmInline
    value class Plan(private val bits: Int) {
        val action get() = if (bits < 0) null else byId[bits and 255]
        val drawKey get() = bits
        val reverseColors get() = bits >= 0 && bits and 4096 != 0
        val toggledIcon get() = bits >= 0 && bits and 256 != 0
        val toggledLabel get() = bits >= 0 && bits and 512 != 0
        val animateOut get() = bits >= 0 && bits and 1024 != 0
        val consumeSelection get() = bits >= 0 && bits and 2048 != 0
    }
}
