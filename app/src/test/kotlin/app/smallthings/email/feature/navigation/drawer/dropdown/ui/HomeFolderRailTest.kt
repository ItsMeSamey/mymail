package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.app.Activity
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@Config(sdk = [28])
class HomeFolderRailTest : LegacyUiRobolectricTest() {
    @get:Rule val visible = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    private val inbox = UnifiedDisplayFolder(FolderRole.INBOX, 0, 0)
    private val trash = UnifiedDisplayFolder(FolderRole.TRASH, 0, 0)
    private val initial = DrawerContract.State(
        selectedAccountId = UnifiedAccountId,
        selectedFolder = inbox,
        selectedFolderId = inbox.folderId,
        folders = persistentListOf(inbox, trash),
    )
    private val events = mutableListOf<DrawerContract.Event>()
    private val model = object : DrawerContract.ViewModel {
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<DrawerContract.Effect>()
        override fun event(event: DrawerContract.Event) { events.add(event) }
    }

    @Test
    fun selectedIconHasSpokenAndHoverNamesAndActsOnCurrentFolder() = withRail { rail ->
        val first = rail.getChildAt(0) as ImageButton
        val second = rail.getChildAt(1) as ImageButton
        val name = rail.context.getString(R.string.navigation_drawer_dropdown_unified_inbox_title)
        assertEquals(name, first.contentDescription)
        assertEquals(name, first.tooltipText)
        assertNotNull(first.drawable)
        assertTrue(first.isFocusable)
        assertTrue(first.createAccessibilityNodeInfo().isSelected)
        assertFalse(second.createAccessibilityNodeInfo().isSelected)

        val refreshed = inbox.copy(unreadMessageCount = 3)
        model.state.value = initial.copy(folders = persistentListOf(refreshed, trash), selectedFolder = refreshed)
        assertTrue(first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(DrawerContract.Event.OnFolderClick(refreshed)), events)

        rail.visibility = View.GONE
        first.performClick()
        assertEquals(1, events.size)
    }

    @Test
    fun boundClickUsesOnlyAnUnambiguousCurrentAccountSnapshot() = withRail { rail ->
        val inboxButton = requireNotNull(rail.findViewHolderForAdapterPosition(0)).itemView
        val refreshed = inbox.copy(unreadMessageCount = 4)
        // Change the live snapshot but leave the original holder mounted and bound to Inbox.
        model.state.value = initial.copy(folders = persistentListOf(refreshed, trash, trash.copy(starredMessageCount = 1)))
        inboxButton.performClick()
        assertTrue("A duplicate outside the clicked row must invalidate the snapshot", events.isEmpty())

        model.state.value = initial.copy(folders = persistentListOf(trash, refreshed))
        inboxButton.performClick()
        val selected = events.single() as DrawerContract.Event.OnFolderClick
        assertSame("Resolve the displayed ID, not the stale position or payload", refreshed, selected.folder)

        model.state.value = model.state.value.copy(
            selectedAccountId = AccountIdFactory.of("b59e14ac-8547-4bba-b183-9fe5893bf637"),
        )
        inboxButton.performClick()
        assertEquals("The previously bound account must not act after a switch", 1, events.size)
    }

    @Test
    fun pendingTouchCannotActivateReboundHolder() = withRail { rail ->
        val holder = requireNotNull(rail.findViewHolderForAdapterPosition(0))
        val button = holder.itemView
        tap(button)
        assertTrue("Activation must still be queued", events.isEmpty())

        // RecyclerView reuses this button for the second folder before Android delivers PerformClick.
        @Suppress("UNCHECKED_CAST")
        val adapter = rail.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        adapter.onBindViewHolder(holder, 1)
        frames.advance(32)
        assertTrue("A previous press selected a rebound row", events.isEmpty())

        adapter.onBindViewHolder(holder, 0)
        tap(button)
        frames.advance(32)
        assertEquals(listOf(DrawerContract.Event.OnFolderClick(inbox)), events)
    }

    @Test
    fun collapseCancelsPendingPressAndKeyboardStillWorksAfterExpansion() = withRail { rail ->
        val button = requireNotNull(rail.findViewHolderForAdapterPosition(0)).itemView
        tap(button)
        assertTrue(events.isEmpty())
        rail.visibility = View.GONE
        rail.visibility = View.VISIBLE
        frames.advance(32)
        assertTrue("Press from the previous presentation was delivered", events.isEmpty())

        assertTrue(button.requestFocusFromTouch())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(button.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER)))
        }
        frames.advance(32)
        assertEquals(listOf(DrawerContract.Event.OnFolderClick(inbox)), events)
    }

    private fun withRail(check: (HomeFolderRail) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_Email_Light)
        controller.setup().visible().use {
            val rail = HomeFolderRail(activity, model)
            activity.setContentView(rail)
            rail.bind(initial)
            rail.measure(View.MeasureSpec.makeMeasureSpec(96, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            rail.layout(0, 0, 96, 480)
            frames.advance(32)
            check(rail)
        }
    }

    private fun tap(view: View) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, view.width / 2f, view.height / 2f, 0)
            try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }
}
