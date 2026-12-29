package app.smallthingz.bettermail

import android.animation.ValueAnimator
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.core.view.children
import androidx.lifecycle.ViewModelProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MailReaderGestureTest {
    private val senders = listOf("Ada Chen", "Morgan Pierce", "Sam Ortiz")
    private val subjects = listOf("Workshop schedule", "Revised floor plans", "Delivery window for the revised workshop and flooring plans")
    private val bodies = listOf(
        "The workshop starts at nine. Please use the side entrance.",
        "The entrance is wider in this draft.\n\nPlease check the dimensions before Friday.\n" +
            "\nRoom dimensions and materials\n".repeat(30),
        "The tile shipment will arrive on Thursday between two and four.\n\nCan you meet the driver?"
    )
    private fun key(index: Int) = "imap:42:${30 - index}"
    private fun mailbox() = JSONObject().put("folder", 0).put("number", 1).put("cached", true).put("live", false)
        .put("folders", JSONArray().put(JSONObject().put("id", 0).put("key", "INBOX").put("name", "Inbox")))
        .put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "one"))
        .put("owner", JSONArray().put("fixture.invalid").put("one"))
        .put("rows", JSONArray(subjects.indices.map { i ->
            JSONObject().put("id", i).put("key", key(i)).put("subject", subjects[i]).put("sender", senders[i])
                .put("read", true).put("date", 1700000000000L).put("preview", "Brief preview ${i + 1}")
        }))
    private fun message(i: Int) = mailbox().put("trash", i == 2).put("selected", i).put("body", "Header\n\n${bodies[i]}")

    @Test fun readerSwipesAndPredictiveBackKeepTheCorrectDocument() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("appearance", 0).edit().clear().commit()
        val set = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val scale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale")
            .apply { isAccessible = true }.invoke(null)
        set.invoke(null, 1f)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val owner = controller.get()
        ViewModelProvider(owner.viewModelStore, ViewModelProvider.AndroidViewModelFactory(app))[MailModel::class.java]
        controller.setup().visible()
        try {
            controller.windowFocusChanged(true)
            val root = owner.window.decorView
            ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(root, "mAttachInfo"), "mWindowVisibility", View.VISIBLE)
            assertFalse(MailEngine.available)
            val model = owner.model
            assertTrue(model.accounts.value.isEmpty())
            val reads = CopyOnWriteArrayList<Int>()
            val releaseRead = CountDownLatch(1)
            val cache: (JSONObject) -> JSONObject = { request ->
                when (request.getString("action")) {
                    "cache" -> mailbox()
                    "cache-peek" -> {
                        val i = subjects.indices.single { request.getString("key") == key(it) }
                        request.put("body", bodies[i])
                    }
                    "read" -> {
                        val i = request.getInt("id")
                        check(request.getString("key") == key(i))
                        reads.add(i)
                        if (i == 1) check(releaseRead.await(8, TimeUnit.SECONDS))
                        message(i)
                    }
                    else -> error("Unexpected cache request")
                }
            }
            ReflectionHelpers.setField(model, "cachePage", cache)
            model.javaClass.getDeclaredMethod("update", List::class.java).apply { isAccessible = true }
                .invoke(model, listOf(mailbox().getJSONObject("draftOwner")))
            // Keep the transport occupied so navigation uses the synthetic local cache only.
            model.busy.value = true
            model.operationKind.value = MailModel.OperationKind.REFRESH
            fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            fun draw() {
                idle(32)
                root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 360, 640)
                idle(32)
            }
            fun await(condition: () -> Boolean) {
                val deadline = System.nanoTime() + 3_000_000_000L
                while (!condition() && System.nanoTime() < deadline) { Thread.sleep(5); idle(20) }
                draw()
                assertTrue(condition())
            }
            model.page.value = mailbox()
            draw()
            model.reading = true
            model.page.value = message(1)
            idle(350)
            draw()
            val reader = owner.motion.surface().front as MessageReader
            val plain = reader.children.filterIsInstance<ScrollView>().single()
            val count = reader.childCount
            val center = reader.width / 2
            assertTrue(center > 120)
            fun landed(index: Int, scroll: Int = 0) {
                idle(300)
                await { model.page.value.optInt("selected") == index && reader.childCount == count }
                assertSame(reader, owner.motion.surface().front)
                assertTrue(reader.ownsActions(model.page.value))
                assertTrue(reader.documentVisible() && model.reading && plain.isShown)
                assertEquals(bodies[index], (plain.getChildAt(0) as TextView).text.toString())
                assertEquals(senders[index], reader.senderHeading.sender.text.toString())
                assertEquals(scroll, plain.scrollY)
                assertEquals(0f, reader.translationX, 0f)
                reader.children.forEach { assertEquals(0f, it.translationX, 0f) }
                assertEquals(1f, reader.senderHeading.alpha, 0f)
            }
            var downTime = 0L
            fun touch(action: Int, x: Int) {
                val now = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) downTime = now
                val e = MotionEvent.obtain(downTime, now, action, x.toFloat(), reader.height * .6f, 0)
                try { reader.dispatchTouchEvent(e) } finally { e.recycle() }
            }
            fun geometry(header: ViewGroup, body: TextView, target: Int): List<Int> {
                val first = header.getChildAt(0) as ViewGroup
                val title = first.getChildAt(0) as TextView
                val actions = first.getChildAt(1) as ViewGroup
                val metadata = header.getChildAt(1) as ViewGroup
                assertEquals(subjects[target], title.text.toString())
                assertEquals(2, actions.childCount)
                assertEquals("Details", (metadata.getChildAt(0) as TextView).text.toString())
                assertTrue((metadata.getChildAt(1) as TextView).text.isNotEmpty())
                return listOf(title.width, title.lineCount, actions.left, metadata.top, header.height,
                    body.paddingLeft, body.width, body.top + body.baseline)
            }
            fun drag(dx: Int, target: Int): List<Int> {
                touch(MotionEvent.ACTION_MOVE, center + dx)
                draw()
                assertEquals(count + 1, reader.childCount)
                val pane = reader.getChildAt(count) as ViewGroup
                assertEquals(dx.toFloat(), plain.translationX, .01f)
                assertEquals((dx + if (dx < 0) reader.width else -reader.width).toFloat(), pane.translationX, .01f)
                val body = pane.getChildAt(1) as TextView
                await { body.text.toString() == bodies[target] }
                assertSame(pane, reader.getChildAt(count))
                return geometry(pane.getChildAt(0) as ViewGroup, body, target)
            }
            landed(1)
            plain.scrollTo(0, 58)
            assertEquals(58, plain.scrollY)
            touch(MotionEvent.ACTION_DOWN, center)
            drag(-132, 2)
            captureMailScreen(owner, "swiping")
            drag(122, 0)
            touch(MotionEvent.ACTION_CANCEL, center + 122)
            landed(1, 58)
            assertTrue(reads.isEmpty())

            // Edge drags belong to system Back. Cancel Back without losing scroll or the reader.
            for (x in listOf(4, reader.width - 4)) {
                touch(MotionEvent.ACTION_DOWN, x)
                touch(MotionEvent.ACTION_MOVE, center)
                touch(MotionEvent.ACTION_CANCEL, center)
                assertEquals(count, reader.childCount)
            }
            val back = owner.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 200f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(180f, 200f, .5f, BackEventCompat.EDGE_LEFT))
            assertTrue(reader.translationX > 0)
            assertEquals(0f, plain.translationX, 0f)
            back.dispatchOnBackCancelled()
            landed(1, 58)
            assertTrue(reads.isEmpty())

            touch(MotionEvent.ACTION_DOWN, center)
            drag(-120, 2)
            // Window setup can reset the animator scale. Seek the actual settling
            // animation before the looper can run it through to completion.
            set.invoke(null, 1f)
            touch(MotionEvent.ACTION_UP, center - 120)
            val swipe = ReflectionHelpers.getField<MessageSwipe>(reader, "swipe")
            val settle = ReflectionHelpers.getField<ValueAnimator>(swipe, "animation")
            settle.setCurrentFraction(.25f)
            val offset = plain.translationX
            assertTrue("Expected an intermediate offset, got $offset", offset < -120f && offset > -reader.width)
            touch(MotionEvent.ACTION_DOWN, center)
            assertEquals(offset, plain.translationX, .01f)
            touch(MotionEvent.ACTION_MOVE, center + 40)
            assertEquals(offset + 40, plain.translationX, .01f)
            touch(MotionEvent.ACTION_CANCEL, center + 40)
            landed(1, 58)
            assertTrue(reads.isEmpty())

            touch(MotionEvent.ACTION_DOWN, center)
            val incoming = drag(-120, 2)
            touch(MotionEvent.ACTION_UP, center - 120)
            landed(2)
            assertEquals(incoming, geometry(reader.getChildAt(1) as ViewGroup, plain.getChildAt(0) as TextView, 2))
            assertEquals(listOf(2), reads.toList())
            // End of mailbox has no next pane and must not wrap.
            touch(MotionEvent.ACTION_DOWN, center)
            touch(MotionEvent.ACTION_MOVE, center - 132)
            assertEquals(count, reader.childCount)
            touch(MotionEvent.ACTION_UP, center - 132)
            landed(2)
            touch(MotionEvent.ACTION_DOWN, center)
            drag(120, 1)
            val old = model.page.value
            touch(MotionEvent.ACTION_UP, center + 120)
            try {
                idle(350)
                await { reads.lastOrNull() == 1 }
                assertSame(old, model.page.value)
                assertEquals(senders[1], reader.senderHeading.sender.text.toString())
                assertFalse(reader.ownsActions(old))
                val menu = owner.toolbar.menu
                val trash = (0 until menu.size()).map(menu::getItem).single { it.title.toString() == "Trash" }
                assertTrue(menu.performIdentifierAction(trash.itemId, 0))
                for (code in listOf(KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DEL))
                    owner.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                assertTrue(model.hiddenFor(old).isEmpty())
                assertSame(old, model.page.value)
                assertTrue(model.reading)
            } finally {
                releaseRead.countDown()
            }
            landed(1)
            assertFalse(reader.ownsActions(old))
            assertEquals(listOf(2, 1), reads.toList())
        } finally {
            controller.pause().stop().destroy()
            set.invoke(null, scale)
        }
    }
}
