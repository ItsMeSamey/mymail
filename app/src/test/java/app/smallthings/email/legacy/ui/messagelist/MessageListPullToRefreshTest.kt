package app.smallthings.email.legacy.ui.messagelist

import android.content.Context
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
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
        assertThat(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId }).isFalse()
        assertThat(surface.performAccessibilityAction(actionId, null)).isFalse()
        surface.isEnabled = true
        assertThat(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId && it.label == "Sync account" }).isTrue()
        assertThat(surface.performAccessibilityAction(actionId, null)).isTrue()
        assertThat(surface.isRefreshing).isTrue()
        assertThat(surface.performAccessibilityAction(actionId, null)).isFalse()
        assertThat(calls).isEqualTo(1)

        surface.isRefreshing = false
        assertThat(surface.performAccessibilityAction(actionId, null)).isTrue()
        assertThat(calls).isEqualTo(2)
    }
}
