package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.runtime.MonotonicFrameClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerBadgeMotionTest {
    @Test fun `zero scale settles synchronously without asking for a frame`() = withFixture(0f) { f ->
        f.bind(false)
        val old = f.scene(false)
        f.bind(true)
        assertEquals(1, f.host.childCount)
        assertNull(old.parent)
        assertEquals(1f, f.scene(true).alpha, 0f)
        assertEquals(0, f.window.clock.pendingCount)
    }

    @Test fun `native owning clock scales once at half and full speed`() {
        fun alphaAt(scale: Float, millis: Long): Float {
            var result = 0f
            withFixture(scale) { f ->
                f.bind(false)
                f.bind(true)
                f.window.clock.frame(0)
                f.window.clock.frame(millis)
                result = f.scene(true).alpha
                assertTrue(result > 0f && result < 1f)
            }
            return result
        }
        val halfScale = alphaAt(0.5f, 75)
        assertEquals(alphaAt(1f, 150), halfScale, 0.00001f)
        assertTrue(halfScale > alphaAt(1f, 75))
    }

    @Test fun `new account identity snaps and rejects captured old frame`() = withFixture { f ->
        f.bind(false)
        val oldCount = f.scene(false)
        f.bind(true)
        val oldError = f.scene(true)
        f.window.clock.frame(0)
        f.window.clock.frame(80)
        val captured = f.window.clock.capture()
        f.bind(false, identity = "new-account", count = "new count")
        val current = f.scene(false)
        assertNotSame(oldCount, current)
        assertNull(oldCount.parent)
        assertNull(oldError.parent)
        assertEquals(1, f.host.childCount)
        assertEquals(1f, current.alpha, 0f)
        captured(120_000_000L)
        assertSame(current, f.host.getChildAt(0))
        assertEquals(1f, current.alpha, 0f)
        assertEquals(0, f.window.clock.pendingCount)
    }

    @Test fun `same error state refreshes both scenes without restarting fade`() = withFixture { f ->
        f.bind(false, count = "1")
        f.bind(true, count = "1")
        f.window.clock.frame(0)
        f.window.clock.frame(80)
        val countScene = f.scene(false)
        val errorScene = f.scene(true)
        val oldCountAlpha = countScene.alpha
        val oldErrorAlpha = errorScene.alpha
        f.bind(true, count = "99")
        assertSame(countScene, f.scene(false))
        assertSame(errorScene, f.scene(true))
        assertEquals(oldCountAlpha, countScene.alpha, 0f)
        assertEquals(oldErrorAlpha, errorScene.alpha, 0f)
        assertEquals("99", (countScene.getChildAt(0) as TextView).text.toString())
        assertEquals(1, f.window.clock.pendingCount)
        f.window.clock.frame(300)
        assertEquals(1, f.host.childCount)
        assertSame(errorScene, f.host.getChildAt(0))
        assertEquals(1f, errorScene.alpha, 0f)
    }

    @Test fun `rapid Boolean reversals reuse two scenes and preserve presented alpha`() = withFixture { f ->
        f.bind(false)
        val count = f.scene(false)
        f.bind(true)
        val error = f.scene(true)
        f.window.clock.frame(0)
        f.window.clock.frame(120)
        val countAlpha = count.alpha
        val errorAlpha = error.alpha
        assertTrue(countAlpha > 0f && countAlpha < 1f)
        assertTrue(errorAlpha > 0f && errorAlpha < 1f)
        f.bind(false)
        assertSame(count, f.scene(false))
        assertSame(error, f.scene(true))
        assertEquals(countAlpha, count.alpha, 0f)
        assertEquals(errorAlpha, error.alpha, 0f)
        f.bind(true)
        assertEquals(2, f.host.childCount)
        assertEquals(countAlpha, count.alpha, 0f)
        assertEquals(errorAlpha, error.alpha, 0f)
        f.window.clock.frame(150)
        f.window.clock.frame(2000)
        assertEquals(1, f.host.childCount)
        assertSame(error, f.host.getChildAt(0))
        assertEquals(1f, error.alpha, 0f)
        assertNull(count.parent)
    }

    @Test fun `detach settles and a renewed owning scope resumes later changes`() = withFixture { f ->
        f.bind(false)
        f.bind(true)
        f.window.clock.frame(0)
        f.window.clock.frame(80)
        val oldBatch = f.window.clock.capture()
        f.row.removeView(f.host)
        assertEquals(1f, f.scene(true).alpha, 0f)
        assertEquals(1, f.host.childCount)
        f.window.scope.cancel()
        f.renewWindow()
        f.attachHost()
        f.bind(false)
        val incoming = f.scene(false)
        assertEquals(0f, incoming.alpha, 0f)
        oldBatch(200_000_000L)
        assertEquals(0f, incoming.alpha, 0f)
        f.window.clock.frame(0)
        f.window.clock.frame(100)
        assertTrue(incoming.alpha > 0f && incoming.alpha < 1f)
        f.window.clock.frame(300)
        assertEquals(1, f.host.childCount)
        assertSame(incoming, f.host.getChildAt(0))
        assertEquals(1f, incoming.alpha, 0f)
    }

    @Test fun `hidden badge snaps and a queued hidden frame only settles`() = withFixture { f ->
        f.bind(false)
        f.row.visibility = View.INVISIBLE
        f.bind(true)
        assertEquals(1f, f.scene(true).alpha, 0f)
        assertEquals(0, f.window.clock.pendingCount)
        f.row.visibility = View.VISIBLE
        f.bind(false)
        f.window.clock.frame(0)
        f.window.clock.frame(80)
        val captured = f.window.clock.capture()
        f.row.visibility = View.INVISIBLE
        captured(100_000_000L)
        assertEquals(1, f.host.childCount)
        assertEquals(1f, f.scene(false).alpha, 0f)
        assertEquals(0, f.window.clock.pendingCount)
    }

    @Test fun `badge decorations hide retired accessibility and pass taps to outer row`() = withFixture { f ->
        f.bind(false)
        val outgoing = f.scene(false)
        f.bind(true)
        val incoming = f.scene(true)
        f.layout()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, outgoing.importantForAccessibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, incoming.importantForAccessibility)
        assertFalse(outgoing.hasFocusable())
        assertFalse(incoming.hasFocusable())
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
        val up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, 20f, 20f, 0)
        try {
            assertTrue(f.row.dispatchTouchEvent(down))
            assertTrue(f.row.dispatchTouchEvent(up))
        } finally {
            down.recycle()
            up.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, f.rowClicks)
        assertEquals(0, f.decorationClicks)
    }

    @Test fun `recycling clears all visuals and rejects already captured callbacks`() = withFixture { f ->
        f.bind(false)
        f.bind(true)
        f.window.clock.frame(0)
        val captured = f.window.clock.capture()
        f.motion.clear()
        assertEquals(0, f.host.childCount)
        captured(100_000_000L)
        assertEquals(0, f.host.childCount)
        f.bind(true, identity = "another-account")
        assertEquals(1, f.host.childCount)
        assertEquals(1f, f.scene(true).alpha, 0f)
        assertEquals(0, f.window.clock.pendingCount)
    }

    private class Frames : MonotonicFrameClock {
        private val pending = mutableListOf<(Long) -> Unit>()
        val pendingCount get() = pending.size
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
            suspendCancellableCoroutine { continuation ->
                val callback: (Long) -> Unit = { time ->
                    continuation.resumeWith(runCatching { onFrame(time) })
                }
                pending.add(callback)
                continuation.invokeOnCancellation { pending.remove(callback) }
            }

        // Like a real dispatcher's dequeued batch, capture may outlive cancellation.
        fun capture(): (Long) -> Unit {
            val batch = pending.toList()
            pending.clear()
            return { time -> batch.forEach { it(time) } }
        }
        fun frame(millis: Long) = capture()(millis * 1_000_000L)
    }

    private class Window(scale: Float) {
        val clock = Frames()
        val duration = object : MotionDurationScale { override val scaleFactor = scale }
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() + clock + duration)
    }

    private class Fixture(val row: FrameLayout, scale: Float) {
        val host = FrameLayout(row.context)
        private val windows = mutableListOf<Window>()
        var window = Window(scale).also(windows::add)
            private set
        val motion = NativeDrawerBadgeMotion(host) { window.scope }
        private val scenes = mutableMapOf<Boolean, FrameLayout>()
        var rowClicks = 0
        var decorationClicks = 0

        init {
            row.setOnClickListener { rowClicks++ }
            attachHost()
        }
        fun attachHost() {
            row.addView(host, FrameLayout.LayoutParams(120, 40))
            layout()
        }
        fun renewWindow() {
            window = Window(1f).also(windows::add)
        }
        fun bind(error: Boolean, identity: String = "account", count: String = "1") {
            motion.bind(identity, error, animate = true) { key, scene ->
                scenes[key] = scene
                scene.removeAllViews()
                scene.addView(TextView(scene.context).apply {
                    text = if (key) "error" else count
                    isFocusable = true
                    setOnClickListener { decorationClicks++ }
                }, FrameLayout.LayoutParams(100, 32))
            }
        }
        fun scene(error: Boolean) = checkNotNull(scenes[error])
        fun layout() {
            row.requestLayout()
            row.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            row.layout(0, 0, 320, 80)
        }
        fun close() {
            motion.clear()
            windows.forEach { it.scope.cancel() }
        }
    }

    private fun withFixture(scale: Float = 1f, block: (Fixture) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val row = FrameLayout(controller.get())
            controller.get().setContentView(row, ViewGroup.LayoutParams(320, 80))
            controller.windowFocusChanged(true)
            val fixture = Fixture(row, scale)
            assertTrue(fixture.host.isAttachedToWindow && fixture.host.isShown)
            try { block(fixture) } finally { fixture.close() }
        }
    }
}
