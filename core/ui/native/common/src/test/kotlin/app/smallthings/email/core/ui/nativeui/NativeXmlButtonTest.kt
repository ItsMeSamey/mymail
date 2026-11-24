package app.smallthings.email.core.ui.nativeui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeXmlButtonTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private var previousScale: String? = null
    private var previousNumericScale = 1f

    @Before
    fun disableDecorativeFrames() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        previousScale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        previousNumericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertTrue(Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f))
        assertFalse(ValueAnimator.areAnimatorsEnabled())
    }

    @After
    fun restoreDecorativeFrames() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousNumericScale)
        } finally {
            Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
        }
    }

    @Test
    fun bindingAnUnchangedLabelOrEnabledStateKeepsMeasuredText() {
        withButton { controller, _, button ->
            button.text = "Save"
            layoutWindow(controller.get())
            assertFalse(button.label.isLayoutRequested)
            button.text = "Save"
            button.isEnabled = true
            assertFalse(button.label.isLayoutRequested)
            val editable = StringBuilder("Save").append(" draft")
            button.text = editable
            assertEquals("Save draft", button.label.getText())
            editable.append(" now")
            button.text = editable
            assertEquals("Save draft now", button.label.getText())
        }
    }

    @Test
    fun xmlLabelIdentityVisibilityAndDisabledStateReachNativeView() {
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.id, "@android:id/button1")
            .addAttribute(android.R.attr.text, "Download remainder")
            .addAttribute(android.R.attr.enabled, "false")
            .addAttribute(android.R.attr.visibility, "gone")
            .addAttribute(android.R.attr.contentDescription, "Download the remaining message")
            .addAttribute(android.R.attr.drawableStart, "@android:drawable/ic_menu_gallery")
            .build()
        withButton(attrs) { _, _, button ->
            assertEquals(android.R.id.button1, button.id)
            assertEquals("Download remainder", button.text)
            assertEquals("Download remainder", button.label.getText())
            assertEquals("Download the remaining message", button.contentDescription)
            assertEquals(View.GONE, button.visibility)
            assertFalse(button.isEnabled)
            assertFalse(button.performClick())
            button.visibility = View.VISIBLE
            layout(button)
            assertTrue(button.measuredHeight >= button.minimumTouchTargetDp * button.resources.displayMetrics.density)
        }
    }

    @Test
    fun sourceListenerSurvivesPaletteRebindAndTemporaryDetachWithoutLosingAdmissionGuards() {
        withButton { _, host, button ->
            var clicks = 0
            button.id = android.R.id.button1
            button.setOnClickListener {
                assertSame(button, it)
                assertEquals(android.R.id.button1, it.id)
                clicks++
            }
            assertInteractive(button)
            val label = button.label
            assertTrue(button.performClick())
            assertEquals(1, clicks)

            button.setText(android.R.string.ok)
            button.rebindAppearance()
            button.dispatchConfigurationChanged(Configuration(button.resources.configuration))
            assertSame(label, button.label)
            assertEquals(button.context.getText(android.R.string.ok), button.text)
            assertTrue(button.performClick())
            assertEquals(2, clicks)

            button.isEnabled = false
            assertFalse(button.performClick())
            assertEquals(2, clicks)
            button.isEnabled = true
            host.removeView(button)
            assertFalse(button.performClick())
            host.addView(button)
            layout(host)
            assertInteractive(button)
            assertTrue(button.performClick())
            assertEquals(3, clicks)

            button.close()
            button.isEnabled = true
            assertFalse(button.performClick())
            assertEquals(3, clicks)
        }
    }

    @Test
    fun nativeMergedAccessibilityUsesTheRetainedSourceClickListener() {
        withButton { _, _, button ->
            button.text = "Show images"
            assertInteractive(button)
            // Before a consumer binds its listener, the native action must terminate safely.
            assertFalse(button.performClick())
            button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)

            var clicks = 0
            button.setOnClickListener {
                assertSame(button, it)
                clicks++
            }
            assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(1, clicks)
            button.rebindAppearance()
            button.dispatchConfigurationChanged(Configuration(button.resources.configuration))
            assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(2, clicks)
            var replacementClicks = 0
            button.setOnClickListener { replacementClicks++ }
            button.text = "Download remainder"
            button.rebindAppearance()
            assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(2, clicks)
            assertEquals(1, replacementClicks)

            button.isEnabled = false
            assertFalse(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(2, clicks)
            button.isEnabled = true
            button.close()
            assertFalse(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(2, clicks)
            assertEquals(1, replacementClicks)
        }
    }

    @Test
    fun visibilityAndWindowInterruptionCancelPendingPointerAndKeyActivation() {
        withButton { controller, _, button ->
            var clicks = 0
            button.setOnClickListener { clicks++ }
            assertInteractive(button)
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN,
                button.width / 2f, button.height / 2f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            val up = MotionEvent.obtain(downTime, downTime + 1, MotionEvent.ACTION_UP,
                button.width / 2f, button.height / 2f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try {
                assertTrue("The pointer must first be admitted", button.dispatchTouchEvent(down))
                button.visibility = View.INVISIBLE
                button.visibility = View.VISIBLE
                button.dispatchTouchEvent(up)
                assertEquals(0, clicks)
            } finally {
                down.recycle()
                up.recycle()
            }

            assertTrue(button.requestFocus())
            assertTrue("The key must first be admitted",
                button.onKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            controller.windowFocusChanged(false).windowFocusChanged(true)
            button.onKeyUp(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            assertEquals(0, clicks)
            assertTrue(button.performClick())
            assertEquals(1, clicks)
        }
    }

    private fun withButton(
        attrs: android.util.AttributeSet? = null,
        block: (ActivityController<Activity>, FrameLayout, NativeXmlButton) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        // Admit the empty real window before attaching native animation/input owners.
        controller.windowFocusChanged(true)
        val host = FrameLayout(activity)
        val button = NativeXmlButton(activity, attrs)
        try {
            host.addView(button)
            activity.setContentView(host)
            layoutWindow(activity)
            block(controller, host, button)
        } finally {
            button.close()
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun assertInteractive(button: NativeXmlButton) {
        assertTrue(button.isAttachedToWindow)
        assertTrue(button.isShown)
        assertTrue(button.hasWindowFocus())
        assertTrue(button.width > 0 && button.height > 0)
        assertEquals(View.VISIBLE, button.windowVisibility)
        val visibleBounds = Rect()
        assertTrue("The real window must expose nonempty button bounds", button.getGlobalVisibleRect(visibleBounds))
        assertFalse(visibleBounds.isEmpty)
        assertTrue("The native merged accessibility node must be present", button.mergedRowAccessibility.isNodePresent())
    }

    private fun layoutWindow(activity: Activity) {
        // Native standalone accessibility uses global visible bounds, including every ancestor.
        // Laying out only the content frame leaves the decor's clipping geometry unestablished.
        activity.window.decorView.apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private fun layout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
