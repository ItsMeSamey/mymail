package app.smallthings.email.legacy.activity.setup.signature

import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.view.NativeMessageBodyView
import android.webkit.WebView
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt
import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import kotlinx.collections.immutable.persistentListOf
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract
import app.smallthings.email.android.R
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import android.widget.EditText
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.SettingsToggleRow
import java.time.Duration

@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SignatureVisibilityTest : RobolectricTest() {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Activity>
    private lateinit var root: FrameLayout
    private val owner = TestOwner()
    private var previousPaused = false
    private var previousDelay = Duration.ZERO
    private val closables = mutableListOf<AutoCloseable>()
    private var scale = .5f
    private var sampledScale = Float.NaN

    @Before fun setUp() {
        previousPaused = ShadowChoreographer.isPaused()
        previousDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(R.style.Theme_Legacy_Test)
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(true)
        }
        val decor = controller.get().window.decorView
        assertTrue(decor.isAttachedToWindow && decor.hasWindowFocus())
        assertEquals(View.VISIBLE, decor.windowVisibility)
        root = FrameLayout(controller.get())
        root.setViewTreeLifecycleOwner(owner)
        owner.registry.currentState = Lifecycle.State.STARTED
        controller.get().setContentView(root)
    }

    @After fun tearDown() {
        try {
            closables.asReversed().forEach { it.close() }
            if (::controller.isInitialized) controller.pause().stop().destroy()
        } finally {
            ShadowChoreographer.setFrameDelay(previousDelay)
            ShadowChoreographer.setPaused(previousPaused)
        }
    }

    private fun host(slides: Boolean = false, initiallyVisible: Boolean = true): Pair<SignatureVisibility, Button> {
        val host = SignatureVisibility(controller.get(), slides) { scale.also { sampledScale = it } }
        closables += host
        val child = Button(controller.get()).apply { text = "synthetic"; isAllCaps = false }
        host.addView(child, FrameLayout.LayoutParams(-1, 100))
        host.show(initiallyVisible)
        root.addView(host, FrameLayout.LayoutParams(-1, -2))
        layout()
        assertTrue(host.isAttachedToWindow)
        return host to child
    }

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 400, 800)
    }

    private fun advance(milliseconds: Long) {
        // A paused display receiver emits at most one vsync per clock tick.
        val main = shadowOf(Looper.getMainLooper())
        var remaining = milliseconds
        while (remaining > 0) {
            val step = minOf(remaining, 16L)
            main.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
    }

    @Test fun zeroScaleSettlesBothDirectionsImmediately() {
        val (host, child) = host(slides = true)
        scale = 0f
        host.show(false)
        assertEquals(0f, sampledScale, 0f)
        assertEquals(View.GONE, host.visibility)
        assertFalse(host.admitsInput)
        host.show(true)
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals(1f, host.alpha, 0f)
        assertEquals(0f, child.translationY, 0f)
        assertTrue(host.admitsInput)
    }

    @Test fun fadeRetainsFullHeightUntilExitAndUsesHalfScale() {
        val (host, _) = host()
        host.show(false)
        advance(64)
        assertEquals(.5f, sampledScale, 0f)
        assertTrue(host.alpha > 0f && host.alpha < 1f)
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals(100, host.height)
        assertFalse(host.admitsInput)
        advance(1000)
        assertEquals(View.GONE, host.visibility)
    }

    @Test fun rapidReversalKeepsPresentedPoseAndCannotCompleteOldExit() {
        val (host, child) = host(slides = true)
        host.show(false)
        advance(64)
        val opacity = host.alpha
        val offset = child.translationY
        assertTrue(opacity > 0f && opacity < 1f)
        host.show(true)
        assertEquals(opacity, host.alpha, 0.000001f)
        assertEquals(offset, child.translationY, 0.0001f)
        advance(1000)
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals(1f, host.alpha, 0f)
        assertEquals(0f, child.translationY, 0f)
    }

    @Test fun hiddenFirstPreviewMeasuresBeforeSlidingFromHalfHeight() {
        val (host, child) = host(slides = true, initiallyVisible = false)
        host.show(true)
        layout()
        assertEquals(0f, host.alpha, 0f)
        assertEquals(-50f, child.translationY, 0f)
        advance(64)
        assertTrue(child.translationY > -50f && child.translationY < 0f)
        advance(1000)
        assertEquals(0f, child.translationY, 0f)
    }

    @Test fun hiddenPreviewUsesRemeasuredHeightBeforeEntrance() {
        val (host, child) = host(slides = true)
        host.show(false)
        advance(1000)
        child.layoutParams = child.layoutParams.apply { height = 160 }
        child.requestLayout()
        host.show(true)
        layout()
        assertEquals(160, host.height)
        assertEquals(-80f, child.translationY, 0f)
        assertEquals(0f, host.alpha, 0f)
        advance(1000)
        assertEquals(0f, child.translationY, 0f)
    }

    @Test fun retiringCancelsOldTouchEvenIfShownBeforeFingerUp() {
        val (host, child) = host()
        var clicks = 0
        child.setOnClickListener { clicks++ }
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 30f, 30f, 0)
            try { host.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN)
        host.show(false)
        host.show(true)
        touch(MotionEvent.ACTION_UP)
        advance(1000)
        assertEquals(0, clicks)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        advance(32)
        assertEquals(1, clicks)
    }

    @Test fun retiringCancelsHeldKeyBeforeRapidReentry() {
        val (host, child) = host()
        var clicks = 0
        child.setOnClickListener { clicks++ }
        assertTrue(child.requestFocus())
        val down = SystemClock.uptimeMillis()
        host.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        host.show(false)
        host.show(true)
        child.requestFocus()
        host.dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        advance(32)
        assertEquals(0, clicks)
    }

    @Test fun stopAndDetachSettleWithoutStaleFramesRestoringRetiredContent() {
        val (host, child) = host(slides = true)
        host.show(false)
        advance(64)
        owner.registry.currentState = Lifecycle.State.CREATED
        assertEquals(View.GONE, host.visibility)
        assertFalse(host.admitsInput)
        owner.registry.currentState = Lifecycle.State.STARTED
        host.show(true)
        advance(64)
        root.removeView(host)
        assertFalse(host.admitsInput)
        assertEquals(1f, host.alpha, 0f)
        assertEquals(0f, child.translationY, 0f)
        advance(1000)
        root.addView(host)
        layout()
        assertEquals(View.VISIBLE, host.visibility)
        assertEquals(1f, host.alpha, 0f)
    }

    @Test fun actualSignatureRetainsEditorAndRejectsFreshCallbacksWhileExitingOrClosed() {
        val events = mutableListOf<AccountSetupCompositionContract.Event>()
        val content = SignatureContent(controller.get()) { events += it }
        closables += content
        val state = AccountSetupCompositionContract.State.EMPTY.copy(
            useSignature = true, signature = "kept",
            signatureLocations = persistentListOf(0 to "Above", 1 to "Below"),
            selectedSignatureLocations = 0 to "Above",
        )
        content.bind(state)
        root.addView(content, FrameLayout.LayoutParams(-1, -2))
        layout()
        val editor = descendants(content).filterIsInstance<EditText>().single()
        editor.setSelection(2)
        assertTrue(editor.requestFocus())
        content.bind(state)
        assertTrue(editor.hasFocus())
        val clear = descendants(content).filterIsInstance<MaterialActionButton>()
            .single { it.label.toString() == controller.get().getString(R.string.account_settings_signature_clear_label) }
        val html = descendants(content).filterIsInstance<SettingsToggleRow>().last()
        val below = descendants(content).filterIsInstance<MaterialActionButton>().single { it.label == "Below" }
        html.performClick()
        assertTrue(events.contains(AccountSetupCompositionContract.Event.OnFormatSignatureAsHtmlCheck(true)))
        below.performClick()
        assertTrue(events.contains(AccountSetupCompositionContract.Event.SignatureLocationChange(1 to "Below")))
        events.clear()
        content.bind(state.copy(useSignature = false))
        clear.performClick()
        html.performClick()
        assertTrue(events.isEmpty())
        content.bind(state)
        assertSame(editor, descendants(content).filterIsInstance<EditText>().single())
        assertEquals("kept", editor.text.toString())
        assertEquals(2, editor.selectionStart)
        content.bind(state.copy(useSignature = false))
        editor.setText("ignored hidden edit")
        below.performClick()
        assertTrue(events.isEmpty())
        content.bind(state.copy(signature = ""))
        clear.performClick()
        assertTrue(events.isEmpty())
        content.close()
        clear.performClick()
        html.performClick()
        assertTrue(events.isEmpty())
    }

    private fun assertRetired(body: NativeMessageBodyView) {
        assertNull(ReflectionHelpers.getField<Any?>(body, "imageResolver"))
        assertEquals(0, body.childCount)
    }

    private fun loadedPreview(body: NativeMessageBodyView, html: String): WebView {
        // The debounce must already have elapsed. Drain only current tasks while the
        // document is prepared off-thread, without advancing the next deadline.
        assertNotNull(ReflectionHelpers.getField<Any?>(body, "imageResolver"))
        val deadline = System.nanoTime() + 8_000_000_000L
        while (body.childCount == 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(4)
        }
        val browser = checkNotNull(body.getChildAt(0) as? WebView)
        assertTrue(browser.isAttachedToWindow)
        assertTrue(html in shadowOf(browser).lastLoadDataWithBaseURL.data)
        return browser
    }

    @Test fun equalBindsKeepThePreviewDeadlineAndHiddenHtmlCannotReturnOnReopen() {
        val content = SignatureContent(controller.get()) {}
        closables += content
        root.addView(content, FrameLayout.LayoutParams(-1, -2))
        val config = WebViewConfig(false, true, 100)
        val state = AccountSetupCompositionContract.State.EMPTY.copy(useSignature = true, saveSignatureAsHtml = true,
            signature = "one", signaturePreviewHtmlText = "<p>one</p>", webViewConfig = config)
        content.bind(state)
        layout()
        val body = descendants(content).filterIsInstance<NativeMessageBodyView>().single()
        advance(200)
        content.bind(state)
        advance(120) // after the first deadline, before a restarted one
        val first = loadedPreview(body, "<p>one</p>")
        content.bind(state.copy(webViewConfig = config.copy(textZoom = 150)))
        advance(320)
        val reconfigured = loadedPreview(body, "<p>one</p>")
        assertNotSame(first, reconfigured)
        assertFalse(first.isAttachedToWindow)
        assertEquals((150 * body.resources.configuration.fontScale).roundToInt(), reconfigured.settings.textZoom)
        val next = state.copy(signature = "two", signaturePreviewHtmlText = "<p>two</p>")
        content.bind(next)
        content.bind(next.copy(saveSignatureAsHtml = false))
        assertRetired(body)
        advance(320)
        assertRetired(body)
        content.bind(next)
        assertSame(body, descendants(content).filterIsInstance<NativeMessageBodyView>().single())
        advance(320)
        loadedPreview(body, "<p>two</p>")
        content.bind(state)
        content.close()
        advance(320)
        assertRetired(body)
    }

    @Test fun masterToggleAndMissingConfigRetireBeforeReschedulingExactlyOnce() {
        val content = SignatureContent(controller.get()) {}
        closables += content
        root.addView(content, FrameLayout.LayoutParams(-1, -2))
        val cfg = WebViewConfig(false, true, 100)
        val state = AccountSetupCompositionContract.State.EMPTY.copy(useSignature = true, saveSignatureAsHtml = true,
            signaturePreviewHtmlText = "<p>fixture</p>", webViewConfig = cfg)
        content.bind(state)
        layout()
        val body = descendants(content).filterIsInstance<NativeMessageBodyView>().single()
        advance(200)
        content.bind(state.copy(useSignature = false))
        advance(120)
        assertRetired(body)
        content.bind(state.copy(webViewConfig = null))
        advance(320)
        assertRetired(body)
        content.bind(state)
        advance(200)
        content.bind(state)
        assertRetired(body)
        advance(120)
        loadedPreview(body, "<p>fixture</p>")
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
}
