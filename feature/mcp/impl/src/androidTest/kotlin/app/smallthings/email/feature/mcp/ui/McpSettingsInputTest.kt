package app.smallthings.email.feature.mcp.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSegmentedControl

/** Isolated settings controls only: no production Activity, controller, provider or mail store. */
@RunWith(AndroidJUnit4::class)
class McpSettingsInputTest {
    @Test fun largeFontSelectorHasReachableTargetsAndCancelsTouch(): Unit = IsolatedVisualDisplay.runIfRequested {
        org.junit.Assume.assumeTrue(mcpFontScaleOverride() == 2.0f)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val baseline = android.content.res.Configuration(app.resources.configuration)
        withActivity("Save") { scenario ->
            scenario.onActivity { it.installSelector() }
            await {
                var ready = false
                scenario.onActivity { ready = it.selectorTarget.isLaidOut && it.selectorTarget.hasWindowFocus() }
                ready
            }
            scenario.onActivity { activity ->
                requireLargeMcpFont(activity)
                val target = activity.selectorTarget
                requireMcpTouchTarget(target)
                val minimum = kotlin.math.round(48f * activity.resources.displayMetrics.density).toInt()
                val bounds = listOf("ALLOW", "ASK", "DENY").map { id ->
                    val chip = activity.choice(id)
                    android.graphics.Rect(0, 0, chip.width, chip.height).also {
                        target.offsetDescendantRectToMyCoords(chip, it)
                        check(it.width() >= minimum)
                        check(it.left >= 0 && it.right <= target.width)
                    }
                }.sortedBy { it.left }
                check(bounds.zipWithNext().all { (a, b) -> a.right <= b.left })
                // The platform CheckBox keeps its native text/interaction semantics.
                // Exercise the custom48dp forwarding host, including its padded edge.
                val allow = activity.choice("ALLOW")
                val rect = android.graphics.Rect(0, 0, allow.width, allow.height)
                target.offsetDescendantRectToMyCoords(allow, rect)
                val x = rect.exactCenterX()
                val y = 1f.coerceAtMost(target.height / 2f)
                val down = SystemClock.uptimeMillis()
                fun event(action: Int) {
                    val e = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        IsolatedVisualDisplay.beforeLocalInput(activity, target.rootView)
                        target.dispatchTouchEvent(e)
                    } finally { e.recycle() }
                }
                activity.policyChanges.set(0)
                event(android.view.MotionEvent.ACTION_DOWN)
                event(android.view.MotionEvent.ACTION_UP)
            }
            await {
                var selected = false
                scenario.onActivity { selected = it.policyChanges.get() == 1 && it.selectedPermission == "ALLOW" }
                selected
            }
            scenario.onActivity { activity ->
                activity.policyChanges.set(0)
                val target = activity.selectorTarget
                val chip = activity.choice("DENY")
                val rect = android.graphics.Rect(0, 0, chip.width, chip.height)
                target.offsetDescendantRectToMyCoords(chip, rect)
                val down = SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_CANCEL,
                    android.view.MotionEvent.ACTION_UP)) {
                    val e = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        rect.exactCenterX(), target.height / 2f, 0)
                    e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        IsolatedVisualDisplay.beforeLocalInput(activity, target.rootView)
                        target.dispatchTouchEvent(e)
                    } finally { e.recycle() }
                }
                assertEquals(0, activity.policyChanges.get())
                assertEquals("ALLOW", activity.selectedPermission)
            }
        }
        assertEquals(baseline, app.resources.configuration)
    }


    @Test fun saveKeyPressCannotSurvivePauseAndResume() = withActivity("Save") { scenario ->
        proveActiveKeyRoute(scenario)
        scenario.onActivity { activity ->
            assertTrue(activity.action.button.isFocused)
            assertTrue(activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        }
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        awaitReady(scenario)
        scenario.onActivity { activity ->
            activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        assertNoAction(scenario)
    }

    @Test fun connectKeyPressCannotSurviveWindowFocusLossAndRegain() = withActivity("Connect") { scenario ->
        proveActiveKeyRoute(scenario)
        scenario.onActivity { activity ->
            assertTrue(activity.action.button.isFocused)
            assertTrue(activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            // Dispatch the same Activity callbacks as WindowManager. The button retains focus,
            // making this specifically exercise the production style's input cancellation hook.
            activity.window.callback.onWindowFocusChanged(false)
            activity.window.callback.onWindowFocusChanged(true)
            activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        assertNoAction(scenario)
    }

    @Test fun policySelectorCancelsRetainedKeyWithoutReplacingSelectionOrControl() = withActivity("Save") { scenario ->
        scenario.onActivity { it.installSelector() }
        await {
            var ready = false
            scenario.onActivity { ready = it.selector.isLaidOut && it.selector.hasWindowFocus() }
            ready
        }
        scenario.onActivity { activity ->
            val allow = activity.choice("ALLOW")
            assertTrue(allow.requestFocusFromTouch())
            assertTrue(allow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue(allow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        }
        await {
            var changed = false
            scenario.onActivity { changed = it.policyChanges.get() == 1 && it.selectedPermission == "ALLOW" }
            changed
        }
        scenario.onActivity { activity ->
            activity.policyChanges.set(0)
            val originalControl = activity.selector
            val originalTarget = activity.selectorTarget
            val ask = activity.choice("ASK")
            assertTrue(ask.requestFocusFromTouch())
            assertTrue(ask.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue("Confirm-key DOWN must arm the Android CheckBox", ask.isPressed)
            activity.cancelOwnedInput()
            assertSame(originalControl, activity.selector)
            assertSame(originalTarget, activity.selectorTarget)
            assertSame(ask, activity.choice("ASK"))
            assertTrue(ask.isFocused)
            assertFalse(ask.isPressed)
            assertEquals("ALLOW", activity.selectedPermission)
            ask.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(100)
        scenario.onActivity { activity ->
            assertEquals(0, activity.policyChanges.get())
            assertEquals("ALLOW", activity.selectedPermission)
            val ask = activity.choice("ASK")
            assertTrue(ask.isFocused)
            assertTrue(ask.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue(ask.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        }
        await {
            var changed = false
            scenario.onActivity { changed = it.policyChanges.get() == 1 && it.selectedPermission == "ASK" }
            changed
        }
    }

    private fun proveActiveKeyRoute(scenario: ActivityScenario<McpSettingsInputTestActivity>) {
        scenario.onActivity { activity ->
            assertTrue(activity.action.button.requestFocusFromTouch())
            assertTrue(activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            assertTrue(activity.action.button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        }
        await {
            var called = false
            scenario.onActivity { called = it.calls.get() == 1 }
            called
        }
        scenario.onActivity { it.calls.set(0) }
    }

    private fun withActivity(label: String, block: (ActivityScenario<McpSettingsInputTestActivity>) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().context
        val intent = Intent(context, McpSettingsInputTestActivity::class.java)
            .putExtra(McpSettingsInputTestActivity.LABEL, label).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<McpSettingsInputTestActivity>(intent, IsolatedVisualDisplay.optionsFor(intent)).use { scenario ->
            scenario.onActivity { IsolatedVisualDisplay.checkActivity(it) }
            awaitReady(scenario)
            block(scenario)
        }
    }

    private fun awaitReady(scenario: ActivityScenario<McpSettingsInputTestActivity>) = await {
        var ready = false
        scenario.onActivity { activity ->
            ready = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                activity.action.button.isLaidOut && activity.action.button.hasWindowFocus()
        }
        ready
    }

    private fun assertNoAction(scenario: ActivityScenario<McpSettingsInputTestActivity>) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(100)
        scenario.onActivity { assertEquals(0, it.calls.get()) }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        assertTrue("Synthetic settings control did not become ready", condition())
    }
}

/** Only included in the isolated instrumentation APK. Mirrors the production cancellation hooks. */
class McpSettingsInputTestActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        mcpFontScaleOverride()?.let { scale ->
            applyOverrideConfiguration(android.content.res.Configuration().apply { fontScale = scale })
        }
    }

    private var style: McpNativeStyle? = null
    private lateinit var content: FrameLayout
    internal lateinit var selector: NativeSegmentedControl
        private set
    internal lateinit var selectorTarget: ReverbSegmentedTouchTarget
        private set
    internal var selectedPermission = "ASK"
        private set
    val policyChanges = AtomicInteger()
    internal lateinit var action: McpButton
        private set
    val calls = AtomicInteger()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        content = FrameLayout(this)
        setContentView(content)
        val native = McpNativeStyle(this, reverbUiEnvironment()).also { style = it }
        action = native.button(intent.getStringExtra(LABEL) ?: "Save", primary = true) { calls.incrementAndGet() }
        content.addView(action.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    internal fun installSelector() {
        check(!::selector.isInitialized)
        val native = requireNotNull(style)
        val environment = native.environment
        val choices = listOf(NativeChoice("ALLOW", "Allow"), NativeChoice("ASK", "Ask"), NativeChoice("DENY", "Block"))
        selector = environment.appearance.settingsSelectors.createSegmentedControl(
            this, environment.colors.settingsControls, environment.textDensity.density,
            inputAllowed = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        )
        selector.onSelectionRequest = { id ->
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                selectedPermission = id
                policyChanges.incrementAndGet()
                selector.bind(choices, selectedPermission, environment.colors.settingsControls, environment.textDensity.density)
                true
            } else false
        }
        selector.bind(choices, selectedPermission, environment.colors.settingsControls, environment.textDensity.density)
        selectorTarget = ReverbSegmentedTouchTarget(this, selector) {
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        native.own(selectorTarget)
        content.addView(selectorTarget, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = action.view.height + native.dp(16) })
    }

    internal fun choice(id: String): NativeChip {
        fun find(view: View): NativeSegmentedChoice? {
            if (view is NativeSegmentedChoice) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return requireNotNull(requireNotNull(find(selector)).choiceView(id))
    }

    internal fun cancelOwnedInput() { requireNotNull(style).cancelInput() }

    override fun onPause() {
        style?.cancelInput()
        super.onPause()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) style?.cancelInput()
        super.onWindowFocusChanged(hasFocus)
    }
    override fun onDestroy() {
        try { style?.close(); style = null } finally { super.onDestroy() }
    }
    companion object { const val LABEL = "synthetic_mcp_action_label" }
}
