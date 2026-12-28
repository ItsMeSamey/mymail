package app.smallthingz.bettermail

import android.os.Looper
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
}
