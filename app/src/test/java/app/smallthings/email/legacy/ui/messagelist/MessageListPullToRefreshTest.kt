package app.smallthings.email.legacy.ui.messagelist

import android.content.Context
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class MessageListPullToRefreshTest : RobolectricTest() {
    @Test
    fun accessibilityRefreshFollowsAvailabilityAndAllowsOneRequestAtATime() {
        val context: Context = RuntimeEnvironment.getApplication()
        val surface = SwipeRefreshLayout(context)
        val list = RecyclerView(context)
        surface.addView(FrameLayout(context).apply { addView(list) })
        var calls = 0
        surface.bindMessageListRefresh(list, "Sync account") { calls++ }
        val actionId = R.id.message_list_pull_to_refresh

        surface.isEnabled = false
        assertFalse(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId })
        assertFalse(surface.performAccessibilityAction(actionId, null))
        surface.isEnabled = true
        assertTrue(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId && it.label == "Sync account" })
        assertTrue(surface.performAccessibilityAction(actionId, null))
        assertTrue(surface.isRefreshing)
        assertFalse(surface.performAccessibilityAction(actionId, null))
        assertEquals(1, calls)

        surface.isRefreshing = false
        assertTrue(surface.performAccessibilityAction(actionId, null))
        assertEquals(2, calls)
    }
}
