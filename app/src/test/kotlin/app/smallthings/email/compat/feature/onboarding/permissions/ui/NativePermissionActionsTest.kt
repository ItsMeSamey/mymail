package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.view.KeyEvent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativePermissionActionsTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun `initial binding snaps and same target does not restart a fade`() {
        val motion = PermissionActionMotion()
        motion.target(false, true)
        assertEquals(0f, motion.nextAlpha)
        assertEquals(1f, motion.skipAlpha)
        assertFalse(motion.running)
        motion.target(true, true)
        motion.frame(0, 1f)
        motion.frame(75_000_000, 1f)
        val alpha = motion.nextAlpha
        assertTrue(alpha > 0f && alpha < 1f)
        motion.target(true, true)
        assertEquals(alpha, motion.nextAlpha)
        motion.frame(300_000_000, 1f)
        assertFalse(motion.running)
        assertEquals(1f, motion.nextAlpha)
        assertEquals(0f, motion.skipAlpha)
    }

    @Test
    fun `rapid reversal preserves both presented values and settles the latest target`() {
        val motion = PermissionActionMotion()
        motion.target(false, false)
        motion.target(true, true)
        motion.frame(0, 1f)
        motion.frame(100_000_000, 1f)
        val next = motion.nextAlpha
        val skip = motion.skipAlpha
        motion.target(false, true)
        assertEquals(next, motion.nextAlpha)
        assertEquals(skip, motion.skipAlpha)
        motion.frame(3_000_000_000, 1f)
        assertFalse(motion.running)
        assertEquals(0f, motion.nextAlpha)
        assertEquals(1f, motion.skipAlpha)
    }

    @Test
    fun `half duration scale is applied once and zero scale finishes`() {
        val motion = PermissionActionMotion()
        motion.target(false, false)
        motion.target(true, true)
        motion.frame(0, .5f)
        motion.frame(149_000_000, .5f)
        assertTrue(motion.running)
        motion.frame(150_000_000, .5f)
        assertFalse(motion.running)
        motion.target(false, true)
        motion.frame(150_000_001, 0f)
        assertFalse(motion.running)
        assertEquals(1f, motion.skipAlpha)
    }

    @Test
    fun `changing system scale preserves elapsed progress in both directions`() {
        for ((initialScale, changedScale) in listOf(.5f to 1f, 1f to .5f)) {
            fun started() = PermissionActionMotion().apply {
                target(false, false)
                target(true, true)
                frame(0, initialScale)
                frame(100_000_000, initialScale)
            }
            val changed = started()
            val reference = started()
            val before = changed.nextAlpha
            changed.frame(101_000_000, changedScale)
            val equivalentDelta = (1_000_000 * initialScale / changedScale).toLong()
            reference.frame(100_000_000 + equivalentDelta, initialScale)
            assertTrue(changed.nextAlpha >= before)
            assertEquals(reference.nextAlpha, changed.nextAlpha)
            assertEquals(reference.skipAlpha, changed.skipAlpha)
        }
    }

    @Test
    fun `settling clears hidden elapsed time before the next transition`() {
        val motion = PermissionActionMotion()
        motion.target(false, false)
        motion.target(true, true)
        motion.frame(0, 1f)
        motion.frame(100_000_000, 1f)
        motion.settle()
        motion.target(false, true)
        motion.frame(50_000_000_000, 1f)
        assertEquals(1f, motion.nextAlpha)
        assertEquals(0f, motion.skipAlpha)
        motion.frame(50_100_000_000, 1f)
        assertTrue(motion.nextAlpha > 0f && motion.nextAlpha < 1f)
    }

    @Test
    fun `retired native buttons reject direct clicks and stale key up after reversal`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        var clicks = 0
        val content = PermissionsContent(activity, "Email") { if (it == PermissionsContract.Event.NextClicked) clicks++ }
        try {
            activity.setContentView(content.view)
            content.bind(State(isLoading = false, isNextButtonVisible = false))
            layout(content.view)
            assertTrue(content.view.isAttachedToWindow && content.view.hasWindowFocus())
            assertEquals(View.VISIBLE, content.view.windowVisibility)
            val next = content.view.findViewById<View>(R.id.onboarding_permissions_next_button)
            val skip = content.view.findViewById<View>(R.id.onboarding_permissions_skip_button)
            assertEquals(next, content.view.findViewWithTag<View>("onboarding_permissions_next_button"))
            assertEquals(skip, content.view.findViewWithTag<View>("onboarding_permissions_skip_button"))
            skip.performClick()
            assertEquals(1, clicks)
            val skipGate = skip.parent as ViewGroup
            assertTrue(skip.requestFocus())
            assertTrue(skip.hasFocus())
            skipGate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            content.bind(State(isLoading = false, isNextButtonVisible = true))
            skip.performClick()
            assertEquals(1, clicks)
            assertTrue(next.hasFocus())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, skip.importantForAccessibility)
            content.refreshAppearance()
            skip.performClick()
            assertEquals(1, clicks)
            next.performClick()
            assertEquals(2, clicks)
            content.bind(State(isLoading = false, isNextButtonVisible = false))
            skipGate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            assertEquals(2, clicks)
            skip.performClick()
            assertEquals(3, clicks)
            content.close()
            skip.performClick()
            next.performClick()
            assertEquals(3, clicks)
        } finally {
            content.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `stop and detach revoke direct native action authority`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        var clicks = 0
        val content = PermissionsContent(activity, "Email") { if (it == PermissionsContract.Event.NextClicked) clicks++ }
        try {
            val outside = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
            val root = FrameLayout(activity).apply {
                addView(content.view, FrameLayout.LayoutParams(-1, -1))
                addView(outside, FrameLayout.LayoutParams(100, 100))
            }
            activity.setContentView(root)
            content.bind(State(isLoading = false, isNextButtonVisible = true))
            layout(root)
            assertTrue(content.view.isAttachedToWindow && content.view.hasWindowFocus())
            assertEquals(View.VISIBLE, content.view.windowVisibility)
            val next = content.view.findViewById<View>(R.id.onboarding_permissions_next_button)
            next.performClick()
            assertEquals(1, clicks)
            assertTrue(next.requestFocus())
            controller.pause().stop()
            next.performClick()
            assertEquals(1, clicks)
            assertTrue(outside.requestFocus())
            // The window already exists. Restore its lifecycle and drive only the frames needed
            // to present it, instead of draining all callbacks from active native controls.
            val wasPaused = ShadowChoreographer.isPaused()
            try {
                ShadowChoreographer.setPaused(true)
                controller.start().resume()
                var frames = 0
                while ((!next.isShown || next.windowVisibility != View.VISIBLE) && frames < 8) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    frames++
                }
                assertTrue(next.isAttachedToWindow && next.isShown)
                assertEquals(View.VISIBLE, next.windowVisibility)
            } finally {
                ShadowChoreographer.setPaused(wasPaused)
            }
            assertTrue(outside.hasFocus())
            next.performClick()
            assertEquals(2, clicks)
            activity.setContentView(FrameLayout(activity))
            next.performClick()
            assertEquals(2, clicks)
        } finally {
            content.close()
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
