package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InboxRefilingTest {
    @Test
    fun `stale mismatched and crossed replies cannot consume a newer action`() {
        val pending = InboxPendingActions()
        val copy = InboxPendingActions.Kind.COPY
        val move = InboxPendingActions.Kind.MOVE
        val spam = InboxPendingActions.Kind.SPAM
        val delete = InboxPendingActions.Kind.DELETE
        val picker = InboxPendingActions.Channel.Picker
        val positive = InboxPendingActions.Channel.Positive
        val negative = InboxPendingActions.Channel.Negative
        val target = MessageReference(AccountIdFactory.create(), 42L, "uid")
        val targets = InboxPendingActions.Targets(listOf(target), threaded = true)
        val previousDelete = pending.issue(delete, targets)
        val currentSpam = pending.issue(spam, targets)
        assertNull(pending.consume(delete, previousDelete, positive))
        assertNull(pending.consume(delete, currentSpam, negative))
        assertNull(pending.consume(spam, previousDelete, negative))
        assertNull(pending.consume(spam, null, positive))
        assertNull(pending.consume(spam, currentSpam, picker, Long.MAX_VALUE))
        val swipe = checkNotNull(pending.consume(spam, currentSpam, negative))
        assertEquals(InboxPendingActions.Outcome.RestoreSwipe, swipe.outcome)
        assertSame(target, swipe.request.targets.messages.single())
        val pickerId = pending.issue(copy, targets) // a synchronous cancellation effect can install this
        pending.retire(swipe.request)
        assertNull(pending.consume(spam, currentSpam, positive))
        assertNull(pending.consume(move, pickerId, picker, 8L))
        assertNull(pending.consume(copy, pickerId, positive))
        assertNull(pending.consume(copy, "old", picker, 8L))
        assertEquals(InboxPendingActions.Outcome.Consume, pending.consume(copy, pickerId, picker, -1L)?.outcome)
        assertNull(pending.consume(copy, pickerId, picker, 8L))
        val second = pending.issue(move, targets)
        val dispatched = checkNotNull(pending.consume(move, second, picker, Long.MAX_VALUE))
        assertEquals(InboxPendingActions.Outcome.Refile, dispatched.outcome)
        assertTrue(dispatched.request.targets.threaded)
        assertSame(target, dispatched.request.targets.messages.single())
    }

    @Test
    fun `delete dispatch needs both proof vectors and consumes exactly once`() {
        val pending = InboxPendingActions()
        val kind = InboxPendingActions.Kind.DELETE
        val positive = InboxPendingActions.Channel.Positive
        val rows = listOf(MessageReference(AccountIdFactory.create(), 4L, "one"))
        val broken = InboxPendingActions.DeleteRows(longArrayOf(9), longArrayOf())
        val invalid = pending.issue(kind, InboxPendingActions.Targets(rows, threaded = false, deleteRows = broken))
        assertEquals(InboxPendingActions.Outcome.Consume, pending.consume(kind, invalid, positive)?.outcome)
        assertNull(pending.consume(kind, invalid, positive))

        val proof = InboxPendingActions.DeleteRows(longArrayOf(Long.MAX_VALUE), longArrayOf(100))
        val valid = pending.issue(kind, InboxPendingActions.Targets(rows, threaded = false, deleteRows = proof))
        val dispatched = checkNotNull(pending.consume(kind, valid, positive))
        assertEquals(InboxPendingActions.Outcome.Delete, dispatched.outcome)
        assertSame(proof, dispatched.request.targets.deleteRows)
        assertTrue(pending.isLatest(dispatched.request))
        pending.issue(InboxPendingActions.Kind.SPAM, InboxPendingActions.Targets(rows, threaded = false))
        assertEquals(false, pending.isLatest(dispatched.request))
    }

    @Test
    fun `routes stable full-width source batches and drops the selected destination`() {
        val owner = AccountIdFactory.create()
        val wide = (1L shl 40) + 7
        val destination = 5L
        val folders = listOf(wide, destination, 7L, wide, 7L)
        val rows = folders.mapIndexed { index, id -> MessageReference(owner, id, index.toString()) }
        val move = checkNotNull(InboxRefiling.plan(rows, destination, InboxRefiling.Operation.MOVE, true))
        val actual = mutableListOf<Pair<Long, List<MessageReference>>>()
        move.forEachBatch { source, batch -> actual.add(source to batch) }
        assertEquals(InboxRefiling.Dispatch.MoveThreads, move.dispatch)
        assertEquals(listOf(wide to listOf(rows[0], rows[3]), 7L to listOf(rows[2], rows[4])), actual)
        assertNull(InboxRefiling.plan(listOf(rows[1]), destination, InboxRefiling.Operation.COPY, false))
        assertNull(InboxRefiling.commonAccount(rows + rows[0].copy(accountId = AccountIdFactory.create())))
    }
}
