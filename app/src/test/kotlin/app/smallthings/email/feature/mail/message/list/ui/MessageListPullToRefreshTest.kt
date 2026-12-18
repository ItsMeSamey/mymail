package app.smallthings.email.legacy.ui.messagelist

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class MessageListPullToRefreshTest : RobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h780dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun emptyMailboxAcceptsAPullStartingOnItsVisibleHint() {
        val host = Robolectric.buildActivity(Activity::class.java)
        val activity = host.get()
        activity.setTheme(R.style.Theme_Email_Light)
        try {
            host.setup().visible()
            activity.setContentView(R.layout.message_list_fragment)
            val root = activity.findViewById<View>(R.id.message_list_coordinator)
            val surface = root.findViewById<SwipeRefreshLayout>(R.id.swiperefresh)
            val list = root.findViewById<RecyclerView>(R.id.message_list)
            list.layoutManager = LinearLayoutManager(activity)
            list.adapter = androidx.recyclerview.widget.ConcatAdapter()
            root.findViewById<View>(R.id.message_list_empty).visibility = View.VISIBLE
            val hint = root.findViewById<TextView>(R.id.message_list_empty_hint)
            hint.setText(R.string.message_list_not_synced_hint)
            surface.bindMessageListRefresh(list, "Sync account") {}
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 360, 640)

            val hintOrigin = IntArray(2).also(hint::getLocationInWindow)
            val rootOrigin = IntArray(2).also(root::getLocationInWindow)
            val x = (hintOrigin[0] - rootOrigin[0] + hint.width / 2).toFloat()
            val y = (hintOrigin[1] - rootOrigin[1] + hint.height / 2).toFloat()
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int, offset: Int, elapsed: Long) {
                val event = MotionEvent.obtain(start, start + elapsed, action, x, y + offset, 0)
                try { root.dispatchTouchEvent(event) } finally { event.recycle() }
            }

            assertThat(hint.isShown).isTrue()
            assertThat(list.canScrollVertically(-1)).isFalse()
            assertThat(surface.isRefreshing).isFalse()
            dispatch(MotionEvent.ACTION_DOWN, 0, 0)
            for (step in 1..8) dispatch(MotionEvent.ACTION_MOVE, step * 30, step * 16L)
            dispatch(MotionEvent.ACTION_UP, 240, 150)
            assertThat(surface.isRefreshing).isTrue()
        } finally {
            host.pause().stop().destroy()
        }
    }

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
