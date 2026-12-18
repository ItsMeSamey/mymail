package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.core.android.testing.RobolectricTest
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test

class InboxRemoteSearchTest : RobolectricTest() {
    @Test
    fun rejectedSubmissionLeavesTheSamePageAvailable() {
        val model = InboxRemoteSearch()
        assertThat(model.begin()).isTrue()
        assertThat(model.finish(5)).isTrue()
        val rejected = requireNotNull(model.previewPage(5, 2))
        assertThat(rejected.start to rejected.end).isEqualTo(0 to 2)
        assertThat(model.position).isEqualTo(0)
        assertThat(model.hasMore).isTrue()

        val retried = requireNotNull(model.previewPage(5, 2))
        assertThat(retried.start to retried.end).isEqualTo(0 to 2)
        assertThat(model.commitPage(retried)).isTrue()
        assertThat(model.commitPage(rejected)).isFalse()
        assertThat(model.position).isEqualTo(2)

        val tail = requireNotNull(model.previewPage(5, 0))
        assertThat(tail.start to tail.end).isEqualTo(2 to 5)
        assertThat(model.commitPage(tail)).isTrue()
        assertThat(model.previewPage(5, 0)).isNull()
    }

    @Test
    fun aPreviewCannotCommitAfterTheViewDropsItsRemainder() {
        val model = InboxRemoteSearch()
        assertThat(model.begin()).isTrue()
        assertThat(model.finish(4)).isTrue()
        val page = requireNotNull(model.previewPage(4, 2))
        model.discard()
        assertThat(model.commitPage(page)).isFalse()
        val replacement = InboxRemoteSearch()
        assertThat(replacement.begin()).isTrue()
        assertThat(replacement.finish(4)).isTrue()
        assertThat(replacement.commitPage(page)).isFalse()
        assertThat(replacement.position).isEqualTo(0)
        assertThat(model.finish(4)).isFalse()
        assertThat(model.performed).isTrue()
        assertThat(model.hasMore).isFalse()
    }
}
