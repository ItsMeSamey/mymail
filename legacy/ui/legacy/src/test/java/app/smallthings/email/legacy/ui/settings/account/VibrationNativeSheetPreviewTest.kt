package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.ui.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeSlider

/** Exercises the real native cancellation path; previews are collected, never sent to hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class VibrationNativeSheetPreviewTest {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var renderer: VibrationNativeSheet
    private lateinit var slider: NativeSlider
    private val previews = mutableListOf<Pair<VibratePattern, Int>>()
    private var downTime = 0L

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Legacy_Test)
        // Focus the empty owner before native controls start their frame-driven lifetimes.
        controller.setup().visible().windowFocusChanged(true)
        renderer = VibrationNativeSheet(
            anchor = controller.get().window.decorView,
            title = "Vibration",
            initialEnabled = true,
            entries = listOf("Default"),
            entryValues = listOf(VibratePattern.Default.serialize()),
            initialPattern = VibratePattern.Default,
            initialTimes = 1,
            onPreview = { pattern, times -> previews += pattern to times },
            onAction = {},
            onDismissRequest = {},
        )
        renderer.dialog.show()
        prepareDialogWindow()
        slider = requireNotNull(renderer.dialog.findViewById(R.id.vibrationTimesSeekBar))
        assertTrue(slider.isAttachedToWindow)
        assertTrue(slider.hasWindowFocus())
        assertTrue(slider.width > 0 && slider.height > 0)
    }

    @After
    fun tearDown() {
        if (::renderer.isInitialized) {
            renderer.close()
            renderer.dialog.dismiss()
        }
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    @Test
    fun `binding exposes repeat count range without preview`() {
        assertEquals(1, slider.min)
        assertEquals(10, slider.max)
        assertEquals(1, slider.progress)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun `completed touch previews once with the current repeat count`() {
        beginDrag()
        touch(MotionEvent.ACTION_UP, 0.8f)
        assertEquals(listOf(VibratePattern.Default to renderer.vibrationTimes), previews)
    }

    @Test
    fun `cancelled touch does not preview`() {
        beginDrag()
        touch(MotionEvent.ACTION_CANCEL, 0.8f)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun `focus loss while dragging does not preview`() {
        beginDrag()
        slider.onWindowFocusChanged(false)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun `detaching while dragging does not preview`() {
        beginDrag()
        (slider.parent as ViewGroup).removeView(slider)
        assertTrue(!slider.isAttachedToWindow)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun `retiring while dragging does not preview`() {
        beginDrag()
        renderer.close()
        assertTrue(previews.isEmpty())
        assertTrue(!slider.isUserInteractionActive)
    }

    private fun beginDrag() {
        assertTrue(slider.isAttachedToWindow)
        downTime = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, 0.1f)
        touch(MotionEvent.ACTION_MOVE, 0.8f)
        assertTrue(slider.isUserInteractionActive)
        assertTrue(slider.progress > slider.min)
        assertTrue(renderer.vibrationTimes > 1)
        assertTrue(previews.isEmpty())
    }

    private fun prepareDialogWindow() {
        val decor = requireNotNull(renderer.dialog.window).decorView
        runWindowTasksUntil { decor.isAttachedToWindow }
        assertTrue("Dialog must attach through the real queued traversal", decor.isAttachedToWindow)
        val root = requireNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowRoot.callWindowFocusChanged(true)
        runWindowTasksUntil { decor.hasWindowFocus() }
        assertTrue("Dialog must receive actual window focus", decor.hasWindowFocus())
    }

    private fun runWindowTasksUntil(ready: () -> Boolean) {
        // Process actual window events, stopping at readiness instead of draining ongoing animations.
        val main = shadowOf(Looper.getMainLooper())
        repeat(32) {
            if (ready()) return
            main.runOneTask()
        }
    }

    private fun touch(action: Int, fraction: Float) {
        val x = slider.paddingLeft + (slider.width - slider.paddingLeft - slider.paddingRight) * fraction
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, x, slider.height / 2f, 0,
        )
        try {
            slider.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}
