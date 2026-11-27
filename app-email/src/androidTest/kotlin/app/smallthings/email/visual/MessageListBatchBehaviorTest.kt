package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MessageListBatchBehaviorTest {
    @Test
    fun selectionMarksOnlyChosenMessagesAndCancelLeavesMailboxIntact() =
        MailBehaviorFixture.run("mail-batch-selection") {
            guard()
            val store = GlobalContext.get().get<LocalStoreProvider>()
            val folder = store.getInstance(first.accountId).getFolder("inbox").also { it.open() }
            val other = store.getInstance(second).getFolder("inbox").also { it.open() }
            val initial = folder.messages
            val all = initial.map { it.uid }.toSet()
            check(all == HomeOverviewVisualFixtures.expectedInboxMessageIds)
            val neighborFlags = other.messages.associate { it.uid to it.isSet(Flag.SEEN) }
            folder.setFlags(initial, setOf(Flag.SEEN), false)
            val selected = setOf("07-localpart-exceeds-length-limit", "06-inline-image-attachment")
            val primary = "Localpart of email address exceeds 64 characters"
            val secondary = "Inline image attachment"
            val home = launch(homeIntent) as MessageHomeActivity
            val decor = home.window.decorView
            fun mailbox(expected: Set<String>) = until("exact selected UIDs and unchanged other account") {
                val rows = folder.messages
                rows.map { it.uid }.toSet() == all && rows.filter { it.isSet(Flag.SEEN) }.map { it.uid }.toSet() == expected &&
                    other.messages.associate { it.uid to it.isSet(Flag.SEEN) } == neighborFlags
            }
            fun rowLabel(title: String): View? {
                val list = home.findViewById<RecyclerView>(res("message_list")) ?: return null
                return list.children.mapNotNull { it.findViewById<View>(res("message_list_first_line")) }
                    .singleOrNull { visible(it) && text(it) == title }
            }
            fun selectionTitle(count: Int) = context.getString(
                context.resources.getIdentifier("actionbar_selected", "string", context.packageName), count,
            )
            fun waitSelection(count: Int) = until("actual contextual selection count " + count) {
                capture.onMain { label(decor, selectionTitle(count)) != null }
            }
            fun holdRow() {
                until("first selectable row") { capture.onMain { rowLabel(primary) != null } }
                val down = SystemClock.uptimeMillis()
                val point = capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    val v = checkNotNull(rowLabel(primary))
                    val rect = Rect().also { check(v.getLocalVisibleRect(it)) }
                    val at = IntArray(2).also(v::getLocationInWindow)
                    val origin = IntArray(2).also(decor::getLocationInWindow)
                    (at[0] - origin[0] + rect.exactCenterX()) to (at[1] - origin[1] + rect.exactCenterY())
                }
                fun dispatch(action: Int) = capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    check(point.first in 0f..decor.width.toFloat() && point.second in 0f..decor.height.toFloat())
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        check(decor.dispatchTouchEvent(event))
                    } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN)
                try {
                    SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
                } finally { dispatch(MotionEvent.ACTION_UP) }
                waitSelection(1)
            }
            fun selectTwo() {
                holdRow()
                tap(home, decor) { rowLabel(secondary) }
                waitSelection(2)
            }
            fun selectionBar() = (decor as ViewGroup).descendants.filterIsInstance<NativeMailToolbar>()
                .singleOrNull { visible(it) && label(it, selectionTitle(2)) != null }
            fun back() = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                home.onBackPressedDispatcher.onBackPressed()
            }
            fun captureReadRows(phase: String, chosen: Boolean) {
                fun current() = capture.onMain {
                    val list = home.findViewById<RecyclerView>(res("message_list")) ?: return@onMain false
                    listOf(primary, secondary).all { title ->
                        val cell = rowLabel(title)?.let(list::findContainingItemView) as? ViewGroup
                        cell?.descendants?.filterIsInstance<NativeMessageItemView>()?.singleOrNull()?.isSelected == chosen
                    } && (label(decor, selectionTitle(2)) != null) == chosen
                }
                mailbox(selected)
                until("two matching read rows in $phase") { current() }
                capture.captureActivity(home, "mail-batch-$phase")
                check(current())
                mailbox(selected)
            }
            try {
                mailbox(emptySet())
                selectTwo()
                tap(home, decor) { selectionBar()?.findViewById<View>(res("mark_as_read")) }
                mailbox(selected)
                if (InstrumentationRegistry.getArguments().getString("mailBatchRowPixels") == "true") {
                    if (capture.onMain { label(decor, selectionTitle(2)) != null }) back()
                    captureReadRows("read", false)
                    selectTwo()
                    captureReadRows("selected", true)
                    back()
                    captureReadRows("restored", false)
                    instrumentation.sendStatus(0, Bundle().apply { putBoolean("mailBatchRowPixels", true) })
                }
                // Batch flag commands may retain the selection. Read its actual visible state.
                if (capture.onMain { label(decor, selectionTitle(2)) == null }) selectTwo()
                tap(home, decor) { selectionBar()?.findViewById<View>(res("mark_as_unread")) }
                mailbox(emptySet())
                if (capture.onMain { label(decor, selectionTitle(2)) == null }) selectTwo()
                val overflow = context.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
                tap(home, decor) { selectionBar()?.let { label(it, overflow) } }
                click(home, popup(home), string("batch_select_all"))
                waitSelection(all.size)
                back()
                until("selection mode closed") { capture.onMain { label(decor, selectionTitle(all.size)) == null && rowLabel(primary) != null } }
                mailbox(emptySet())
            } finally { finish(home) }
        }
}
