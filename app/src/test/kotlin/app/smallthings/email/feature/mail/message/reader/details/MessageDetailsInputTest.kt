package app.smallthings.email.legacy.ui.messagedetails

import android.app.Activity
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.mailstore.MessageDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@Config(sdk = [28])
class MessageDetailsInputTest : LegacyUiRobolectricTest() {
    @get:Rule val visible = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    @Test fun queuedContactAndOverflowClicksCannotActivateAReboundRecipient() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val host = controller.get()
        host.setTheme(R.style.Theme_Email_Light)
        controller.setup().visible().use {
            val selected = mutableListOf<Participant>()
            val adapter = MessageDetailsAdapter(mock(), FolderIconProvider(), { true }, {},
                contactAction = { selected.add(it) }, overflowAction = { _, _, person -> selected.add(person) })
            val list = RecyclerView(host).apply {
                layoutManager = LinearLayoutManager(host)
                itemAnimator = null
                this.adapter = adapter
            }
            host.setContentView(list)
            val mailbox = Participant("Original", "account@example.invalid", null)
            val updated = mailbox.copy(displayName = "Updated", contactLookupUri = Uri.parse("content://fixture/contacts/2"))
            fun bind(person: Participant, showContactPicture: Boolean = false) {
                adapter.publish(MessageDetailsUi(MessageDate.MissingDate, null, listOf(person),
                    emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null), showContactPicture)
                list.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
                list.layout(0, 0, 360, 500)
            }
            fun control(id: Int) = requireNotNull(list.findViewHolderForAdapterPosition(2)).itemView.findViewById<View>(id)
            fun tap(button: View) {
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, time, action, button.width / 2f, button.height / 2f, 0)
                    try { assertTrue(button.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
            }

            bind(mailbox, showContactPicture = true)
            val participantId = adapter.getItemId(2)
            assertEquals(View.VISIBLE, control(R.id.contact_picture).visibility)
            bind(mailbox, showContactPicture = false)
            assertEquals(participantId, adapter.getItemId(2))
            assertEquals(View.GONE, control(R.id.contact_picture).visibility)

            for (id in listOf(R.id.menu_add_contact, R.id.menu_overflow)) {
                bind(mailbox)
                frames.advance(32)
                val button = control(id)
                assertTrue(button.isShown)
                tap(button)
                assertTrue("Android must still have a click queued", selected.isEmpty())
                bind(updated)
                assertSame("Exercise holder reuse before Android dispatches the click", button, control(id))
                frames.advance(32)
                assertTrue("Previous input activated a new contact or popup", selected.isEmpty())

                tap(button)
                frames.advance(32)
                assertEquals(listOf(updated), selected)
                selected.clear()
            }
        }
    }
}
