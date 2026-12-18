package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Config(sdk = [28])
class ReaderActionBehaviorTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun stagedDeleteNavigatesOnlyForTheExactEnvelopeOrItsStillIndexedRow() {
        val ref = MessageReference(AccountIdFactory.create(), 3L, "synthetic")
        val expected = UiDeleteRow(ref, 7L, 17L)
        val index = mock<MessageListItem>()
        whenever(index.uidValidity).thenReturn(17L)
        whenever(index.databaseId).thenReturn(7L)
        whenever(index.messageReference).thenReturn(ref)
        assertThat(expected.matchesDeleteNavigationSource(null, index)).isTrue()
        assertThat(expected.matchesDeleteNavigationSource(null, null)).isFalse()

        val envelope = mock<LocalMessage>()
        whenever(envelope.databaseId).thenReturn(8L)
        whenever(envelope.makeMessageReference()).thenReturn(ref)
        assertThat(expected.matchesDeleteNavigationSource(envelope, index)).isFalse()
        whenever(envelope.uidValidity).thenReturn(17L)
        whenever(envelope.databaseId).thenReturn(7L)
        whenever(envelope.makeMessageReference()).thenReturn(ref.copy(uid = "changed"))
        assertThat(expected.matchesDeleteNavigationSource(envelope, index)).isFalse()
        whenever(envelope.makeMessageReference()).thenReturn(ref)
        assertThat(expected.matchesDeleteNavigationSource(envelope, null)).isTrue()
        whenever(envelope.uidValidity).thenReturn(18L)
        assertThat(expected.matchesDeleteNavigationSource(envelope, index)).isFalse()

        whenever(index.databaseId).thenReturn(8L)
        assertThat(expected.matchesDeleteNavigationSource(null, index)).isFalse()
        whenever(index.uidValidity).thenReturn(17L)
        whenever(index.databaseId).thenReturn(7L)
        whenever(index.messageReference).thenReturn(ref.copy(folderId = 4L))
        assertThat(expected.matchesDeleteNavigationSource(null, index)).isFalse()
    }

    @Test
    fun readerPopupChoicesAreGroupedAndRespectReplyEligibility() {
        val context = RuntimeEnvironment.getApplication()
        val reply = NativeReaderMenu.entries(context, replies(ReplyAction.REPLY))
        val replyAll = NativeReaderMenu.entries(context, replies(*ReplyAction.entries.toTypedArray()))
        val forward = NativeReaderMenu.entries(context, forwards())
        assertThat(reply.map { it.id }).containsExactly(R.id.reply)
        assertThat(replyAll.map { it.id }).containsExactly(R.id.reply, R.id.reply_all)
        assertThat(forward.map { it.id }).containsExactly(R.id.forward, R.id.forward_as_attachment)
        assertThat(NativeReaderMenu.overflowEntries(context).map { it.id })
            .containsExactly(R.id.edit_as_new_message, R.id.share)
    }

    @Test
    fun oneEligibleReplyRunsImmediatelyAndMultipleEligibleActionsOpenTheNativeMenu() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val anchor = Button(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(anchor) })
        val root = activity.window.decorView
        root.measure(android.view.View.MeasureSpec.makeMeasureSpec(360, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(640, android.view.View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 360, 640)
        val calls = mutableListOf<Int>()
        try {
            val single = replies(ReplyAction.REPLY)
            assertThat(NativeReaderMenu.choose(anchor, activity, single) { calls += it }).isEqualTo(null)
            assertThat(calls).containsExactly(R.id.reply)
            for (plan in listOf(replies(*ReplyAction.entries.toTypedArray()), forwards())) {
                val popup = requireNotNull(NativeReaderMenu.choose(anchor, activity, plan) { calls += it })
                popup.show()
                assertThat(popup.isShowing).isTrue()
                assertThat(calls).containsExactly(R.id.reply)
                popup.close()
                assertThat(popup.isShowing).isFalse()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun replies(vararg actions: ReplyAction) = NativeReaderMenu.plan(R.id.reader_header_reply) { actions.asList() }
    private fun forwards() = NativeReaderMenu.plan(R.id.reader_header_forward) { error("Forward must not probe replies") }
}
