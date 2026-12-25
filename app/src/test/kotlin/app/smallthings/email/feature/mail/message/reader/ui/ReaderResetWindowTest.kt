package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.activity.mountAdaptiveMailWindow
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NonLockingScrollView
import assertk.assertions.isEqualTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [28], qualifiers = "w360dp-h800dp-port-mdpi")
class ReaderResetWindowTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun cleanSinglePaneTraversalKeepsWindowChildren() = exercise(false)
    @Test fun cleanSplitTraversalKeepsWindowChildren() = exercise(true)
    @Test fun returnDuringSinglePaneLayoutKeepsWindowChildren() = exercise(false, Step.RETURN)
    @Test fun acquireDuringSinglePaneLayoutKeepsWindowChildren() = exercise(false, Step.ACQUIRE)
    @Test fun trimDuringSplitLayoutKeepsWindowChildren() = exercise(true, Step.TRIM)
    @Test fun returnDuringSplitLayoutKeepsWindowChildren() = exercise(true, Step.RETURN)

    private enum class Step { RETURN, ACQUIRE, TRIM }

    private fun exercise(split: Boolean, step: Step? = null) {
        Robolectric.buildActivity(FragmentActivity::class.java).use { controller ->
            val home = controller.get()
            home.setTheme(R.style.Theme_Legacy_Test)
            controller.create().start().postCreate(null)
            val panes = home.mountAdaptiveMailWindow()
            val initialWidth = if (split) 1200 else 360
            controller.resume().visible().windowFocusChanged(true)
            val decor = home.window.decorView as ViewGroup
            val content = home.findViewById<FrameLayout>(android.R.id.content)
            val ordinaryContent = home.findViewById<FrameLayout>(R.id.content_container)
            val focusTarget = View(home).apply { isFocusableInTouchMode = true }
            ordinaryContent.addView(focusTarget, FrameLayout.LayoutParams(8, 8))
            fun traverse(width: Int) {
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, width, 800)
                assertEquals(split, panes.isSplit)
                assertTrue(home.findViewById<View>(R.id.message_list_container).isShown)
                assertEquals(split, home.findViewById<View>(R.id.message_view_container).isShown)
            }
            traverse(initialWidth)
            assertEquals(initialWidth, decor.width)
            assertTrue(focusTarget.isAttachedToWindow && focusTarget.hasWindowFocus())
            assertTrue(focusTarget.requestFocus())
            assertSame(focusTarget, decor.findFocus())

            fun resizeDuring(operation: () -> Unit) {
                var called = false
                // View.layout dispatches the child's listener before its parent finishes layout.
                // Assert here, before the framework consumes the next cached child index.
                content.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                        oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                        content.removeOnLayoutChangeListener(this)
                        val roots = generateSequence<View>(ordinaryContent) { it.parent as? View }
                            .filterIsInstance<ViewGroup>().toList()
                        val before = roots.map { it.directChildren() }
                        operation()
                        assertEquals("A reset must preserve every traversing ancestor child in order",
                            before, roots.map { it.directChildren() })
                        called = true
                    }
                })
                traverse(initialWidth - 8)
                assertTrue("The real content frame must be laid out from decor", called)
                assertSame(focusTarget, decor.findFocus())
                assertEquals(initialWidth - 8, decor.width)
            }
            if (step == null) {
                resizeDuring { }
                return@use
            }

            ReaderBodyPool(home).use { pool ->
                val lease = pool.acquire(home)
                if (step != Step.RETURN) pool.release(lease)
                resizeDuring {
                    when (step) {
                        Step.RETURN -> pool.release(lease)
                        Step.ACQUIRE -> assertSame(lease, pool.acquireReady(home))
                        Step.TRIM -> pool.trim()
                    }
                }
                assertNull(lease.parent)
                if (step == Step.RETURN) assertSame(lease, pool.acquireReady(home))
                assertFalse(pool.hasReady)
            }
        }
    }

    private fun ViewGroup.directChildren() = (0 until childCount).map(::getChildAt)
}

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

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class RecipientNamesViewTest : RobolectricTest() {
    @Test
    fun rtlNamesAndAdditionalCountUseLocalBoundsInAnOffsetRow() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_RTL)
        fixture.bindRecipients()

        assertEquals(View.VISIBLE, fixture.count.visibility)
        assertTrue(fixture.count.text.isNotEmpty())
        assertTrue(fixture.count.left >= 0 && fixture.count.right < fixture.names.left)
        assertEquals(fixture.count.measuredWidth, fixture.count.width)
        assertEquals("RTL recipient text must end at the row's local right edge", fixture.row.width, fixture.names.right)
        assertEquals(fixture.names.measuredWidth, fixture.names.width)
    }

    @Test
    fun ltrNamesAndAdditionalCountStayInsideAnOffsetRow() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_LTR)
        fixture.bindRecipients()

        assertEquals(View.VISIBLE, fixture.count.visibility)
        assertEquals(0, fixture.names.left)
        assertEquals(fixture.names.measuredWidth, fixture.names.width)
        assertTrue(fixture.count.left > fixture.names.right && fixture.count.right <= fixture.row.width)
        assertEquals(fixture.count.measuredWidth, fixture.count.width)
    }

    @Test
    fun aCountThatConsumesTheRowStaysInsideBothLayoutDirections() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val fixture = OffsetRow(direction)
            fixture.row.setRecipients(listOf("Avery", "Casey"), 3)
            fixture.row.measure(View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            fixture.row.layout(0, 0, 1, fixture.row.measuredHeight)
            assertEquals(0, fixture.names.width)
            assertEquals(View.VISIBLE, fixture.count.visibility)
            assertEquals(0, fixture.count.left)
            assertEquals(1, fixture.count.right)
            assertTrue(fixture.count.height < fixture.row.height)
        }
    }

    @Test
    fun clearingAnOffsetRtlRowRemovesThePreviousNamesAndCount() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_RTL)
        fixture.bindRecipients()
        assertTrue(fixture.names.text.isNotEmpty())
        assertEquals(View.VISIBLE, fixture.count.visibility)

        fixture.row.setRecipients(emptyList(), 0)
        fixture.layout()

        assertEquals("", fixture.names.text.toString())
        assertEquals("", fixture.count.text.toString())
        assertEquals(View.GONE, fixture.count.visibility)
    }

    private class OffsetRow(private val direction: Int) {
        private val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Legacy_Test,
        )
        private val parent = FrameLayout(context)
        val row = RecipientNamesView(context, null).apply { layoutDirection = direction }
        val names: TextView = row.findViewById(R.id.recipient_names)
        val count: TextView = row.findViewById(R.id.recipient_count)

        init {
            parent.addView(row, FrameLayout.LayoutParams(200, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.LEFT).apply {
                leftMargin = 37
            })
        }

        fun bindRecipients() {
            row.setRecipients(listOf("Avery", "Casey"), 3)
            layout()
        }

        fun layout() {
            parent.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals(37, row.left)
            assertEquals(200, row.width)
            assertEquals(direction, row.layoutDirection)
        }
    }
}
