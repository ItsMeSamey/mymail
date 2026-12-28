package app.smallthingz.bettermail

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import android.view.MotionEvent
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailboxActivityTest {
    @Test fun pullPastThresholdAndRelease() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        // Lifecycle coroutines report failures to the UI thread, outside JUnit.
        val thread = Thread.currentThread()
        val original = thread.uncaughtExceptionHandler
        val failures = mutableListOf<Throwable>()
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure -> failures.add(failure) }
        try {
            val page = Any()
            var refreshes = 0
            val pull = MailboxPullRefresh(controller.get(), { page }, { true }, { true }) { refreshes++ }
            pull.attachIndicator()
            controller.get().setContentView(pull)
            assertTrue(pull.isAttachedToWindow)
            val density = pull.resources.displayMetrics.density
            fun touch(action: Int, y: Float) {
                val event = MotionEvent.obtain(0, 100, action, 32f, y * density, 0)
                try { pull.dispatchTouchEvent(event) } finally { event.recycle() }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            }
            touch(MotionEvent.ACTION_DOWN, 0f)
            touch(MotionEvent.ACTION_MOVE, 140f)
            touch(MotionEvent.ACTION_UP, 140f)
            assertEquals(1, refreshes)
            touch(MotionEvent.ACTION_DOWN, 0f)
            touch(MotionEvent.ACTION_MOVE, 140f)
            touch(MotionEvent.ACTION_CANCEL, 140f)
            assertEquals(1, refreshes)
            failures.firstOrNull()?.let { throw it }
        } finally {
            thread.uncaughtExceptionHandler = original
            controller.pause().stop().destroy()
        }
    }

    @Test fun startAndRecreate() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun trashDuringRefreshHidesOnlyItsRowAndUndoSurvivesRecreation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val model = controller.get().model
            val row = JSONObject().put("id", 0).put("key", "imap:9:7").put("preview", "Still here")
            val inbox = JSONObject().put("folder", 0).put("number", 1)
                .put("draftOwner", JSONObject().put("host", "fixture.invalid").put("user", "test"))
                .put("folders", JSONArray().put(JSONObject().put("key", "INBOX").put("name", "Inbox").put("id", 0)))
                .put("rows", JSONArray().put(row))
            model.page.value = inbox
            model.operationKind.value = MailModel.OperationKind.REFRESH
            model.busy.value = true
            val undo = requireNotNull(model.transfer(inbox, listOf(row), "trash", null))
            assertEquals(setOf(-1 to "imap:9:7"), model.hidden.value)
            assertNull(model.transfer(inbox, listOf(row), "trash", null))
            controller.recreate()
            assertSame(model, controller.get().model)
            undo()
            assertTrue(model.hidden.value.isEmpty())
            assertEquals("Still here", row.getString("preview"))
            var opened = false
            model.composeFrom(null) { opened = true }
            assertTrue(opened)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
