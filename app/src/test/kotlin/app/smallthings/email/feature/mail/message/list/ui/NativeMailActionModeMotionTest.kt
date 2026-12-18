package app.smallthings.email.legacy.ui.messagelist

import android.animation.ValueAnimator
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.view.ActionMode
import androidx.lifecycle.Lifecycle
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.legacy.ui.messagelist.NativeMailActionModeTest.Host
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowPausedLooper

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMailActionModeMotionTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Host>
    private lateinit var host: Host
    private var previousScale = 1f
    private var stopped = false
    private var previousChoreographerState: Pair<Boolean, Duration>? = null

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        host = controller.get()
        // visible() can leave the initial window traversal queued in a paused looper.
        // Admit motion only after the same window/lifecycle gates used by ToolbarFade.
        val looper = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
        repeat(32) { if (!hasReadyToolbarWindow()) looper.runOneTask() }
        assertTrue("Toolbar must be attached before exercising its fade", host.toolbar.isAttachedToWindow)
        assertTrue("Toolbar ancestors must be shown before exercising its fade", host.toolbar.isShown)
        assertEquals(View.VISIBLE, host.toolbar.windowVisibility)
        assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        host.content.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
        )
        host.content.layout(0, 0, 600, 900)
        previousScale = Settings.Global.getFloat(
            host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        )
        // Looper PAUSED does not stop Choreographer from advancing the clock itself.
        previousChoreographerState = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_STEP_MILLIS))
        ShadowChoreographer.setPaused(true)
    }

    @After
    fun tearDown() {
        try {
            if (!stopped) controller.pause().stop()
            controller.destroy()
        } finally {
            try {
                Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
            } finally {
                previousChoreographerState?.let { (paused, frameDelay) ->
                    try { ShadowChoreographer.setFrameDelay(frameDelay) }
                    finally { ShadowChoreographer.setPaused(paused) }
                }
            }
        }
    }

    @Test
    fun `zero system scale settles selection and restored toolbar immediately`() {
        scale(0f)
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(callback)!!
        assertEquals(1f, incoming().alpha, 0f)
        mode.finish()
        assertEquals(1, callback.destroyed)
        assertEquals(1f, host.toolbar.alpha, 0f)
        assertEquals(1, host.content.childCount)
    }

    @Test
    fun `half system scale completes incoming fade once without double scaling`() {
        scale(0.5f)
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(0f, entering.alpha, 0f)
        idle(40)
        assertTrue("Expected partial fade at 40ms, alpha=${entering.alpha}", entering.alpha > 0f && entering.alpha < 1f)
        idle(30)
        assertTrue("Expected partial fade at 70ms, alpha=${entering.alpha}", entering.alpha > 0f && entering.alpha < 1f)
        idle(40)
        assertEquals(1f, entering.alpha, 0f)
        mode.finish()
    }

    @Test
    fun `rapid replacement cancels old fade without changing new toolbar alpha`() {
        scale(1f)
        val modes = NativeMailActionMode.Controller(host) { host.toolbar }
        val firstCallback = SelectionCallback()
        modes.start(firstCallback)!!
        val outgoing = incoming()
        idle(32)
        val replacement = modes.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(1, firstCallback.destroyed)
        assertEquals(1f, outgoing.alpha, 0f)
        assertEquals(0f, entering.alpha, 0f)
        assertEquals(View.GONE, host.toolbar.visibility)
        idle(200)
        assertEquals(1f, entering.alpha, 0f)
        replacement.finish()
        assertEquals(0f, host.toolbar.alpha, 0f)
        idle(200)
        assertEquals(1f, host.toolbar.alpha, 0f)
    }

    @Test
    fun `owner stop restores original alpha while finish callbacks remain immediate`() {
        scale(1f)
        host.toolbar.alpha = 0.8f
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(callback)!!
        mode.finish()
        assertEquals(1, callback.destroyed)
        assertEquals(0f, host.toolbar.alpha, 0f)
        controller.pause().stop()
        stopped = true
        assertEquals(0.8f, host.toolbar.alpha, 0f)
        idle(200)
        assertEquals(0.8f, host.toolbar.alpha, 0f)
        assertEquals(1, callback.destroyed)
    }

    @Test
    fun `detached incoming surface restores its alpha and stops frame ownership`() {
        scale(1f)
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(0f, entering.alpha, 0f)
        host.content.removeView(entering)
        assertEquals(1f, entering.alpha, 0f)
        idle(200)
        assertEquals(1f, entering.alpha, 0f)
        mode.finish()
    }

    private fun hasReadyToolbarWindow(): Boolean =
        host.toolbar.isAttachedToWindow && host.toolbar.isShown &&
            host.toolbar.windowVisibility == View.VISIBLE &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun scale(value: Float) {
        assertTrue(Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value))
        assertEquals(value, Settings.Global.getFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, -1f), 0f)
        assertEquals(value > 0f, ValueAnimator.areAnimatorsEnabled())
    }

    private fun incoming(): View = (0 until host.content.childCount)
        .map(host.content::getChildAt).single { it !== host.toolbar }

    private fun idle(millis: Long) {
        require(millis >= 0L)
        val start = SystemClock.uptimeMillis()
        var remaining = millis
        while (remaining > 0L) {
            val step = minOf(FRAME_STEP_MILLIS, remaining)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("Frame stepping must not advance extra time", millis, SystemClock.uptimeMillis() - start)
    }

    private companion object {
        const val FRAME_STEP_MILLIS = 16L
    }

    private class SelectionCallback : ActionMode.Callback {
        var destroyed = 0
        override fun onCreateActionMode(mode: ActionMode, menu: Menu) = true
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = true
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(mode: ActionMode) { destroyed++ }
    }
}
