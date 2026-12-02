package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import app.smallthings.email.android.R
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
    fun readerPopupChoicesAreGroupedAndRespectReplyEligibility() {
        val context = RuntimeEnvironment.getApplication()
        val reply = NativeReaderMenu.replyEntries(context, listOf(ReplyAction.REPLY))
        val replyAll = NativeReaderMenu.replyEntries(context, ReplyAction.entries)
        val forward = NativeReaderMenu.forwardEntries(context)
        assertThat(reply.map { it.id }).containsExactly(R.id.reply)
        assertThat(replyAll.map { it.id }).containsExactly(R.id.reply, R.id.reply_all)
        assertThat(forward.map { it.id }).containsExactly(R.id.forward, R.id.forward_as_attachment)
        assertThat(NativeReaderMenu.overflowEntries(context).map { it.id })
            .containsExactly(R.id.edit_as_new_message, R.id.share)
    }

    @Test
    fun holdNamedAccessibilityAndKeyboardShareTheAlternateAndRetireWithTheBinding() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        val activity = controller.get()
        val button = Button(activity).apply {
            isFocusableInTouchMode = true
            text = activity.getString(R.string.reply_action)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(button) })
        assertThat(button.requestFocus()).isTrue()

        var primary = 0
        var alternate = 0
        button.setOnClickListener { primary++ }
        val alternateLabel = activity.getString(R.string.reply_all_action)
        val binding = bindReaderAlternateAction(button, alternateLabel) { alternate++ }
        val accessAction = AccessibilityNodeInfo.ACTION_LONG_CLICK

        try {
            assertThat(button.createAccessibilityNodeInfo().actionList.single { it.id == accessAction }.label.toString())
                .isEqualTo(alternateLabel)
            assertThat(button.performClick()).isTrue()
            assertThat(button.performLongClick()).isTrue()
            assertThat(button.performAccessibilityAction(accessAction, null)).isTrue()

            fun enter(action: Int) = KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_SHIFT_ON)
            assertThat(button.dispatchKeyEvent(enter(KeyEvent.ACTION_DOWN))).isTrue()
            assertThat(button.dispatchKeyEvent(enter(KeyEvent.ACTION_UP))).isTrue()
            assertThat(primary).isEqualTo(1)
            assertThat(alternate).isEqualTo(3)

            binding.close()
            assertThat(button.performAccessibilityAction(accessAction, null)).isFalse()
            assertThat(button.performLongClick()).isFalse()
            assertThat(alternate).isEqualTo(3)
        } finally {
            binding.close()
            controller.pause().stop().destroy()
        }
    }
}
