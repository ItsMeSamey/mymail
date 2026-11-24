package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No Email application, provider, account, mail store or network operation is started. */
@RunWith(AndroidJUnit4::class)
class McpApprovalInputTest {
    @Test fun largeFontSheetHasReachableCustomActionAndUnclippedLabel(): Unit = IsolatedVisualDisplay.runIfRequested {
        org.junit.Assume.assumeTrue(mcpFontScaleOverride() == 2.0f)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val baseline = Configuration(app.resources.configuration)
        val displays = app.getSystemService(android.hardware.display.DisplayManager::class.java)
        fun primaryMetrics() = android.util.DisplayMetrics().also { metrics ->
            @Suppress("DEPRECATION")
            checkNotNull(displays.getDisplay(android.view.Display.DEFAULT_DISPLAY)).getRealMetrics(metrics)
        }
        val primaryBefore = primaryMetrics()
        withSheet { fixture ->
            var x = 0f
            var y = 0f
            main {
                requireLargeMcpFont(fixture.activity)
                requireLargeMcpFont(fixture.sheet.context)
                val target = fixture.button.view.parent as smallthingz.ui.components.NativeButtonTouchTarget
                requireMcpTouchTarget(target)
                requireMcpLabelFits(fixture.button.view.label)
                val location = IntArray(2).also(target::getLocationInWindow)
                x = location[0] + target.width / 2f
                y = location[1] + 1f
                fixture.touch(MotionEvent.ACTION_DOWN, windowX = x, windowY = y)
                fixture.touch(MotionEvent.ACTION_UP, windowX = x, windowY = y)
            }
            await { fixture.calls.get() == 1 }
            fixture.calls.set(0)
            main {
                fixture.touch(MotionEvent.ACTION_DOWN, windowX = x, windowY = y)
                fixture.touch(MotionEvent.ACTION_CANCEL, windowX = x, windowY = y)
                fixture.touch(MotionEvent.ACTION_UP, windowX = x, windowY = y)
            }
            assertNoAction(fixture)
        }
        // The application can follow its last Activity onto the owned display. Its user
        // typography and appearance must remain unchanged when that display has another size.
        val after = app.resources.configuration
        assertEquals(baseline.fontScale, after.fontScale, 0f)
        assertEquals(baseline.uiMode, after.uiMode)
        assertEquals(baseline.locales, after.locales)
        assertEquals(baseline.layoutDirection, after.layoutDirection)
        assertEquals(primaryBefore, primaryMetrics())
    }


    @Test fun unobscuredDownThenObscuredUpNeverApproves() {
        val flags = if (Build.VERSION.SDK_INT >= 29) listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED,
            MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) else listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED)
        for (flag in flags) {
            withSheet { fixture ->
                main { fixture.touch(MotionEvent.ACTION_DOWN); fixture.touch(MotionEvent.ACTION_UP) }
                await { fixture.calls.get() == 1 } // Prove the synthetic coordinates can activate this real native control.
                fixture.calls.set(0)
                main {
                    fixture.touch(MotionEvent.ACTION_DOWN)
                    fixture.touch(MotionEvent.ACTION_UP, flag)
                }
                assertNoAction(fixture)
            }
        }
    }

    @Test fun downThenFocusLostAndRegainedCannotReleaseOldApproval() = withSheet { fixture ->
        main { fixture.touch(MotionEvent.ACTION_DOWN); fixture.touch(MotionEvent.ACTION_UP) }
        await { fixture.calls.get() == 1 }
        fixture.calls.set(0)
        main {
            fixture.touch(MotionEvent.ACTION_DOWN)
            fixture.sheet.dialog.window!!.callback.onWindowFocusChanged(false)
            fixture.sheet.dialog.window!!.callback.onWindowFocusChanged(true)
            fixture.touch(MotionEvent.ACTION_UP)
        }
        assertNoAction(fixture)
    }

    @Test fun keyDownThenPauseResumeCannotReleaseOldApproval() = withSheet { fixture ->
        main {
            assertTrue(fixture.button.view.requestFocusFromTouch())
            assertTrue(fixture.button.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            assertTrue(fixture.button.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        }
        await { fixture.calls.get() == 1 }
        fixture.calls.set(0)
        main {
            assertTrue(fixture.button.view.isFocused)
            assertTrue(fixture.button.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            fixture.activity.ownerState(Lifecycle.State.STARTED)
            fixture.activity.ownerState(Lifecycle.State.RESUMED)
            fixture.button.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        assertNoAction(fixture)
    }

    @Test fun accessibilityApprovalWhilePausedDoesNotExecute() = withSheet { fixture ->
        main {
            assertTrue(fixture.button.view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        await { fixture.calls.get() == 1 }
        fixture.calls.set(0)
        main {
            fixture.activity.ownerState(Lifecycle.State.STARTED)
            fixture.button.view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
            fixture.activity.ownerState(Lifecycle.State.RESUMED)
        }
        assertNoAction(fixture)
    }

    @Test fun closeDoesNotReplaceAWindowCallbackInstalledByAnotherOwner() = withSheet { fixture ->
        main {
            val window = fixture.sheet.dialog.window!!
            val replacement = object : Window.Callback by window.callback {}
            window.callback = replacement
            fixture.sheet.close()
            assertSame(replacement, window.callback)
        }
    }

    private data class Fixture(
        val activity: McpApprovalTestActivity,
        val sheet: McpNativeSheet,
        val button: McpNativeSheet.Button,
        val calls: AtomicInteger,
    ) {
        private var downTime = 0L
        fun touch(action: Int, flags: Int = 0, windowX: Float? = null, windowY: Float? = null) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val position = IntArray(2)
            button.view.getLocationInWindow(position)
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coordinates = MotionEvent.PointerCoords().apply {
                this.x = windowX ?: (position[0] + button.view.width / 2f)
                this.y = windowY ?: (position[1] + button.view.height / 2f)
                pressure = 1f
                size = 1f
            }
            val event = MotionEvent.obtain(downTime, now, action, 1, arrayOf(properties), arrayOf(coordinates),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
            try {
                IsolatedVisualDisplay.beforeLocalInput(activity, sheet.dialog.window!!.decorView)
                sheet.dialog.window!!.callback.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }
    }

    private fun withSheet(block: (Fixture) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = IsolatedVisualDisplay.startActivity(Intent(instrumentation.context, McpApprovalTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as McpApprovalTestActivity
        var fixture: Fixture? = null
        try {
            main {
                val sheet = McpNativeSheet(activity.anchor, "Review", {})
                val calls = AtomicInteger()
                val button = sheet.button(sheet.actions, "Send", filled = true) { calls.incrementAndGet() }
                sheet.paragraph(sheet.body).setText("Synthetic preview")
                fixture = Fixture(activity, sheet, button, calls)
                sheet.show()
            }
            val current = requireNotNull(fixture)
            var last = Int.MIN_VALUE
            var stable = 0
            await {
                var ready = false
                main {
                    val location = IntArray(2)
                    current.button.view.getLocationInWindow(location)
                    stable = if (location[1] == last) stable + 1 else 0
                    last = location[1]
                    ready = stable >= 5 && current.button.view.isLaidOut &&
                        current.sheet.dialog.window?.decorView?.hasWindowFocus() == true
                }
                ready
            }
            block(current)
        } finally {
            main {
                try { fixture?.sheet?.close() } finally {
                    activity.ownerState(Lifecycle.State.RESUMED)
                    activity.finish()
                }
            }
        }
    }

    private fun assertNoAction(fixture: Fixture) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(100)
        assertEquals(0, fixture.calls.get())
    }
    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync { block() }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        assertTrue("Synthetic sheet did not settle", condition())
    }
}

/** Isolated test APK Activity: the lifecycle can be paused without touching production accounts. */
class McpApprovalTestActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        // Apply only this Activity's qualifier before native palette/theme/window resolution.
        // Other input tests retain their original light fixture; locale/font/display metrics are preserved.
        val args = InstrumentationRegistry.getArguments()
        val fixtureNightMode = if (args.getString("visualCapture") == "true") {
            check(args.getString("visualFixtureScope") == "synthetic-mcp-ui")
            McpVisualFixture.nightMode(checkNotNull(args.getString("visualFixture")))
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        applyOverrideConfiguration(Configuration().apply {
            uiMode = fixtureNightMode
            mcpFontScaleOverride()?.let { fontScale = it }
        })
    }

    lateinit var anchor: FrameLayout
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        val args = InstrumentationRegistry.getArguments()
        val nativePaletteWindow = args.getString("mcpDisableWindowForceDark") == "true"
        if (nativePaletteWindow) {
            check(Build.VERSION.SDK_INT >= 29 && args.getString("visualCapture") == "true" &&
                args.getString("visualFixtureScope") == "synthetic-mcp-ui" &&
                args.getString("visualDisplayIsolation") == "private-own-focus")
            theme.applyStyle(app.smallthings.email.feature.mcp.impl.test.R.style.mcp_visual_native_palette, true)
        }
        super.onCreate(savedInstanceState)
        if (nativePaletteWindow && Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        anchor = FrameLayout(this)
        setContentView(anchor)
    }
    fun ownerState(state: Lifecycle.State) { (lifecycle as LifecycleRegistry).currentState = state }
}
