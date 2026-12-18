package app.smallthings.email.legacy.controller

import app.smallthings.email.feature.account.AccountIdFactory
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test

class InboxSyncStatusTest {
    @Test
    fun partialProjectionCannotHideTheNextBusyStateOrStaleFooter() {
        val paint = InboxSyncPaint()
        val idle = InboxSyncStatus.Frame(sequence = 1)
        val partial = InboxSyncStatus.Frame(sequence = 2, busy = true, folderBusy = true)
        val next = InboxSyncStatus.Frame(sequence = 3, busy = true, folderBusy = false, completed = 2, total = 4)

        paint.complete(idle)
        assertThat(paint.begin()).isEqualTo(idle)
        // The partial frame updated the footer, but ownership changed before toolbar publication.
        var footerBusy = partial.folderBusy
        var toolbarBusy = idle.busy
        val previous = paint.begin()
        assertThat(previous).isNull()
        if (previous?.folderBusy != next.folderBusy) footerBusy = next.folderBusy
        if (previous?.busy != next.busy) toolbarBusy = next.busy
        assertThat(footerBusy).isFalse()
        assertThat(toolbarBusy).isTrue()
        paint.complete(next)
        assertThat(paint.begin()).isEqualTo(next)
    }

    @Test
    fun returningOwnerRepaintsUnchangedBusyFrameOnlyUntilItIsAppliedAgain() {
        val paint = InboxSyncPaint()
        val current = InboxSyncStatus.Frame(sequence = 2, busy = true, folderBusy = true, completed = 1, total = 4)
        val oldOwner = paint.ownerRevision
        paint.complete(current)

        // The Activity cleared its progress fields, but mailbox work did not publish another frame.
        val returningOwner = paint.resetOwner()
        assertThat(returningOwner > oldOwner).isTrue()
        assertThat(paint.begin()).isNull()
        paint.complete(current)

        // A collector applying the frame before the posted replay prevents painting it twice.
        assertThat(paint.begin()).isEqualTo(current)
        paint.complete(current)
        assertThat(paint.resetOwner() > returningOwner).isTrue()
    }

    @Test
    fun terminalRetiresOnlyItsOwnWorkAndKeepsTheNewerFolderReading() {
        val account = AccountIdFactory.create()
        val mailbox = InboxSyncStatus.Mailbox(account, 7)
        val status = InboxSyncStatus()
        val old = status.work(mailbox)
        val newer = status.work(mailbox)
        val unrelated = status.work(InboxSyncStatus.Mailbox(account, 9))
        old.start()
        old.progress(1, 4)
        val watched = status.observe(setOf(account), setOf(7), mailbox)
        assertThat(watched.frames.value.completed).isEqualTo(1)
        newer.start()
        newer.progress(5, 7)
        old.finish()
        val stillBusy = watched.frames.value
        assertThat(stillBusy.busy && stillBusy.folderBusy).isTrue()
        assertThat(stillBusy.completed to stillBusy.total).isEqualTo(5 to 7)
        old.finish()
        old.progress(4, 4)
        unrelated.start()
        unrelated.finish()
        assertThat(watched.frames.value).isEqualTo(stillBusy)

        newer.finish()
        assertThat(watched.frames.value.busy).isFalse()
        assertThat(watched.frames.value.folderBusy).isFalse()
        assertThat(watched.frames.value.completed).isEqualTo(0)
        newer.start()
        assertThat(watched.frames.value.busy).isFalse()
    }

    @Test
    fun scopedCompletionSurvivesConflation() {
        val account = AccountIdFactory.create()
        val mailbox = InboxSyncStatus.Mailbox(account, 7)
        val status = InboxSyncStatus()
        val watched = status.observe(setOf(account), setOf(7), mailbox)
        val worker = status.work(mailbox)
        worker.start()
        worker.finish()
        val frame = watched.frames.value  // There was no read of the START frame.
        assertThat(frame.busy).isFalse()
        assertThat(frame.settled > 0).isTrue()

        watched.close()
        val nextView = status.observe(setOf(account), setOf(7), mailbox)
        assertThat(nextView.frames.value.settled).isEqualTo(0)
        val next = status.work(mailbox)
        next.finish() // A backend can exit before issuing its start callback.
        assertThat(nextView.frames.value.settled > 0).isTrue()
        assertThat(watched.frames.value).isEqualTo(frame)
    }
}
