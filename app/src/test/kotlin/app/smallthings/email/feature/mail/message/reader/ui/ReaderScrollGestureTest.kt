package app.smallthings.email.legacy.ui.messageview

import assertk.assertions.isEqualTo
import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.legacy.view.NativeMessageBodyView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.NonLockingScrollView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric

class ReaderScrollGestureTest : RobolectricTest() {
    @Test
    fun readySnapUsesTheSameDistanceAndUserScaleInBothDirections() {
        fun duration(dx: Int, velocity: Int, scale: Float) = readerReadySnapDuration(dx, 1000, velocity, scale)
        assertk.assertThat(duration(400, 5000, 1f)).isEqualTo(160)
        assertk.assertThat(duration(-400, -5000, .5f)).isEqualTo(80)
        assertk.assertThat(duration(400, 100, .5f)).isEqualTo(90)
        assertk.assertThat(duration(-400, -20000, .5f)).isEqualTo(40)
        for (scale in listOf(0f, -.2f, .1f, 2f, Float.NaN)) {
            assertk.assertThat(duration(400, 5000, scale)).isEqualTo(null)
        }
        assertk.assertThat(duration(100, 5000, 1f)).isEqualTo(null)
        assertk.assertThat(duration(400, -5000, 1f)).isEqualTo(null)
        assertk.assertThat(duration(0, 5000, 1f)).isEqualTo(null)
        assertk.assertThat(duration(400, 0, 1f)).isEqualTo(null)
    }

    @Test
    fun readerScrollViewHandlesVerticalDragsOverHeaderAndNativeBody() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activity ->
            val scroll = page(activity.get())
            activity.get().setContentView(scroll)
            layout(scroll)
            layoutMeasuredBody(scroll)
            scroll.scrollTo(0, 60)
            // The body starts 140 pixels below the viewport top after the 60 pixel scroll.
            assertTrue(interceptsDrag(scroll, 110))
            assertTrue(interceptsDrag(scroll, 190))
        }
    }

    @Test
    fun dragUsesTheSelectedPageWhenNeighboringPagesHaveTheSameReaderIds() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val root = activity.layoutInflater.inflate(R.layout.message_view_container, null) as TouchInterceptView
            val pager = root.findViewById<ViewPager2>(R.id.message_viewpager)
            val pages = mutableMapOf<Int, CountingScroll>()
            pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 3
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val view = page(activity).apply {
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                    }
                    return object : RecyclerView.ViewHolder(view) {}
                }
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    pages[position] = holder.itemView as CountingScroll
                }
            }
            pager.offscreenPageLimit = 1
            pager.setCurrentItem(1, false)
            activity.setContentView(root)
            layout(root)
            assertTrue(pages.size >= 2)
            val down = SystemClock.uptimeMillis()
            event(down, MotionEvent.ACTION_DOWN, 220) { root.dispatchTouchEvent(it) }
            pages.values.forEach { it.probes = 0 }
            event(down, MotionEvent.ACTION_MOVE, 140) { root.onInterceptTouchEvent(it) }
            assertTrue(checkNotNull(pages[1]).probes > 0)
            assertTrue(pages.filterKeys { it != 1 }.values.all { it.probes == 0 })
            event(down, MotionEvent.ACTION_CANCEL, 140) { root.dispatchTouchEvent(it) }
        }
    }

    @Test
    fun aSecondPointerDisablesReadySnapUntilTheNextGesture() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val root = controller.get().layoutInflater.inflate(R.layout.message_view_container, null) as TouchInterceptView
            controller.get().setContentView(root)
            val down = SystemClock.uptimeMillis()
            event(down, MotionEvent.ACTION_DOWN, 100) { root.dispatchTouchEvent(it) }
            assertTrue(root.isSinglePointerGesture)
            val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(2) { i -> MotionEvent.PointerCoords().apply { x = 100f + i * 50; y = 100f } }
            for (action in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP)) {
                val both = MotionEvent.obtain(down, down + 10, action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { root.dispatchTouchEvent(both) } finally { both.recycle() }
                assertFalse(root.isSinglePointerGesture)
            }
            event(down, MotionEvent.ACTION_MOVE, 120) { root.dispatchTouchEvent(it) }
            assertFalse(root.isSinglePointerGesture)
            event(down, MotionEvent.ACTION_CANCEL, 140) { root.dispatchTouchEvent(it) }
            assertFalse(root.isSinglePointerGesture)
            event(down + 100, MotionEvent.ACTION_DOWN, 140) { root.dispatchTouchEvent(it) }
            assertTrue(root.isSinglePointerGesture)
            event(down + 100, MotionEvent.ACTION_UP, 140) { root.dispatchTouchEvent(it) }
            assertFalse(root.isSinglePointerGesture)
        }
    }

    @Test
    fun horizontalBodyHitExcludesTranslatedMarginAndFixedDownloadButton() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val root = TouchInterceptView(activity, null)
            val page = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                translationX = 24f
            }
            val scroll = this.page(activity)
            page.addView(scroll, -1, 300)
            val button = android.widget.Button(activity)
            page.addView(button, -1, 100)
            root.addView(page, -1, -1)
            activity.setContentView(root)
            layout(root)
            val web = layoutMeasuredBody(scroll)
            val origin = IntArray(2)
            root.getLocationOnScreen(origin)
            fun hits(x: Int, y: Int) = root.hitsVisibleBody(web, (origin[0] + x).toFloat(), (origin[1] + y).toFloat())
            assertTrue(hits(50, 250))
            assertFalse(hits(8, 250))
            assertFalse(hits(50, 330))
            web.visibility = View.INVISIBLE
            assertFalse(hits(50, 250))
        }
    }

    private fun page(context: Context): CountingScroll {
        val scroll = CountingScroll(context)
        scroll.id = R.id.message_scrollview
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(View(context), -1, 200)
        // Reader content is nested in multiple containers below the native header.
        column.addView(FrameLayout(context).apply {
            addView(NativeMessageBodyView(context).apply { id = R.id.message_content }, -1, 1200)
        }, -1, 1200)
        scroll.addView(column)
        return scroll
    }

    private fun layoutMeasuredBody(scroll: NonLockingScrollView): View {
        val body = scroll.findViewById<View>(R.id.message_content)
        val host = body.parent as FrameLayout
        assertTrue(host.width > 0 && host.height > 0)
        assertTrue(body.width == host.width && body.height == host.height)
        return body
    }

    private class CountingScroll(context: Context) : NonLockingScrollView(context) {
        var probes = 0
        override fun canScrollVertically(direction: Int): Boolean {
            probes++
            return super.canScrollVertically(direction)
        }
    }

    private fun layout(view: View) {
        val spec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, 400, 400)
    }

    private fun interceptsDrag(scroll: NonLockingScrollView, y: Int): Boolean {
        val down = SystemClock.uptimeMillis()
        event(down, MotionEvent.ACTION_DOWN, y) { scroll.onInterceptTouchEvent(it) }
        val intercepted = event(down, MotionEvent.ACTION_MOVE, y - 45) { scroll.onInterceptTouchEvent(it) }
        event(down, MotionEvent.ACTION_CANCEL, y - 45) { scroll.onInterceptTouchEvent(it) }
        return intercepted
    }

    private fun <T> event(down: Long, action: Int, y: Int, block: (MotionEvent) -> T): T {
        val event = MotionEvent.obtain(down, down + (if (action == MotionEvent.ACTION_DOWN) 0L else 20L),
            action, 160f, y.toFloat(), 0)
        return try {
            block(event)
        } finally {
            event.recycle()
        }
    }
}
