package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.backend.MailNativeLibrary

/** Wire for the portable pager owner. All references remain private to the view. */
internal object ReaderPagerWire {
    init { MailNativeLibrary.load() }

    const val SUBMIT = 1
    const val SELECT = 2
    const val DRAG = 3
    const val IDLE = 4
    const val CLOSE = 5
    const val RESULT = 6
    const val EFFECT = 7
    const val FORGET = 8L
    const val IGNORE = 0
    const val MOUNT = 2
    const val DIRECT = 3
    const val DIFF = 4
    const val COMMIT = 5
    const val RELEASE = 6

    const val PROBE_Y = 1
    const val PROBE_X = 2
    const val BACK = 4
    const val FORWARD = 8

    external fun pane(event: Int, scroll: Int, ready: Boolean): Int
    external fun adjacent(selected: Int, count: Int, direction: Int): Int
    external fun direction(previous: Int, selected: Int, last: Int): Int
    external fun renewal(index: Int, offset: Int, selected: Int, neighbor: Int): Int
    external fun projection(length: Int, retained: Int, replacing: Boolean): Int
    external fun reuse(expected: Long, actual: Long, incomplete: Boolean, annotated: Boolean): Boolean

    external fun leases(closed: Boolean, accepting: Boolean, spare: Boolean, loans: Int, prediction: Boolean,
                        finishing: Boolean, destroyed: Boolean, localUnits: Int): Int

    external fun motion(dx: Float, dy: Float, slop: Int, body: Boolean, single: Boolean, rtl: Boolean, last: Int): Int
    external fun target(selected: Int, lower: Int, last: Int): Int
    external fun duration(dx: Int, width: Int, velocity: Int, scale: Float): Int
    external fun preview(left: Int, right: Int, last: Int): Int

    const val RETIRE_IDLE = 1
    const val QUEUE_IDLE = 2
    const val WARM_LIST = 3
    const val WARM_SWIPE = 4
    external fun idleStep(reader: Boolean, owned: Boolean, settled: Boolean, needed: Boolean, drain: Boolean): Int
    external fun idlePermits(current: Boolean, resumed: Boolean, trimmed: Boolean, touched: Boolean,
                             spent: Boolean, gesture: Boolean, capacity: Boolean, provision: Boolean): Boolean

    external fun step(owner: Long, event: Int, ticket: Long, idsCurrent: Boolean, requested: Boolean,
        applied: Boolean, exact: Boolean, fresh: Boolean, present: Boolean): Long

    external fun prepare(owner: Int, event: Int, matched: Int, neighbors: Int, listOwned: Boolean): Int
    external fun selectedPreparationV1(owner: Long, event: Int, ticket: Long, fact: Boolean): Long
    external fun pages(position: Int, previous: Int, standalone: Boolean, collisions: ByteArray?): IntArray?
}
