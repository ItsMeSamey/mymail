package app.smallthingz.bettermail

import android.os.Looper
import android.view.MotionEvent
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class MessageSwipeTest {
    @Test fun followsFingerWithoutNavigatingUntilCommitted() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val ui = controller.get()
            val host = MessageReader(ui)
            ui.setContentView(host)
            host.layout(0, 0, 360, 480)
            val front = host.getChildAt(0)
            val count = host.childCount
            val page = JSONObject()
            val previous = JSONObject()
            var next: JSONObject? = JSONObject()
            val opened = mutableListOf<Int>()
            val swipe = MessageSwipe(ui, host, { page }, { if (it == 1) next else previous },
                { opened.add(it) }) { row ->
                val body = TextView(ui).apply { tag = row }
                body to body
            }
            fun event(action: Int, x: Int, y: Int = 100, intercept: Boolean = false): Boolean {
                val e = MotionEvent.obtain(0, 20, action, x.toFloat(), y.toFloat(), 0)
                return try { if (intercept) swipe.intercept(e) else swipe.touch(e) } finally { e.recycle() }
            }
            fun start(x: Int = 180) = assertFalse(event(MotionEvent.ACTION_DOWN, x, intercept = true))
            fun drag(x: Int, y: Int = 100) = event(MotionEvent.ACTION_MOVE, x, y, true)
            fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            fun restored() {
                settle()
                assertEquals(0f, front.translationX, 0f)
                assertEquals(count, host.childCount)
                assertTrue(opened.isEmpty())
            }
            start(4)
            assertFalse(drag(130))
            start(356)
            assertFalse(drag(220))
            start()
            assertFalse(drag(192, 170))
            assertFalse(drag(310, 170))
            start()
            assertTrue(drag(110))
            assertEquals(-70f, front.translationX, 0f)
            assertSame(next, host.getChildAt(count).tag)
            assertEquals(290f, host.getChildAt(count).translationX, 0f)
            event(MotionEvent.ACTION_MOVE, 155)
            assertEquals(-25f, front.translationX, 0f)
            event(MotionEvent.ACTION_UP, 155)
            restored()
            for (stop in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN)) {
                start()
                assertTrue(drag(315))
                assertSame(previous, host.getChildAt(count).tag)
                assertEquals(135f, front.translationX, 0f)
                assertEquals(135f - host.width, host.getChildAt(count).translationX, 0f)
                event(stop, 315)
                restored()
            }
            start()
            assertTrue(drag(50))
            next = JSONObject()
            event(MotionEvent.ACTION_UP, 50)
            restored()
            start()
            assertTrue(drag(60))
            event(MotionEvent.ACTION_MOVE, 315)
            assertSame(previous, host.getChildAt(count).tag)
            assertEquals(135f, front.translationX, 0f)
            assertEquals(count + 1, host.childCount)
            event(MotionEvent.ACTION_CANCEL, 315)
            restored()
            next = null
            start()
            assertFalse(drag(50))
            start()
            assertTrue(drag(320))
            event(MotionEvent.ACTION_UP, 320)
            settle()
            assertEquals(listOf(-1), opened)
            assertEquals(0f, host.getChildAt(count).translationX, 0f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertSame(previous, host.getChildAt(count).tag)
            assertTrue(event(MotionEvent.ACTION_DOWN, 4, intercept = true))
            event(MotionEvent.ACTION_MOVE, 300)
            event(MotionEvent.ACTION_UP, 300)
            settle()
            assertEquals(listOf(-1), opened)
            next = JSONObject().put("sender", "Back to sender")
            assertTrue(event(MotionEvent.ACTION_DOWN, 180, intercept = true))
            event(MotionEvent.ACTION_MOVE, 40)
            assertEquals(count + 2, host.childCount)
            assertSame(next, host.getChildAt(count + 1).tag)
            event(MotionEvent.ACTION_UP, 40)
            settle()
            assertEquals(listOf(-1, 1), opened)
            assertEquals(count + 1, host.childCount)
            assertSame(next, host.getChildAt(count).tag)
            assertEquals("Back to sender", host.senderHeading.sender.text.toString())
            swipe.reset() // New document adopted after the animation.
            assertEquals(count, host.childCount)
            assertEquals(0f, front.translationX, 0f)
            host.destroy()
        } finally { controller.pause().stop().destroy() }
    }
}
