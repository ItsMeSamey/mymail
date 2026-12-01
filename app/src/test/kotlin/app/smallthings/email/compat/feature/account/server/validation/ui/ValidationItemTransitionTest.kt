package app.smallthings.email.compat.feature.account.server.validation.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class ValidationItemTransitionTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Activity>
    private lateinit var viewport: FrameLayout
    private lateinit var host: ValidationItemTransition
    private lateinit var owner: TestOwner
    private val attachmentEvents = mutableListOf<String>()
    private var originalScale: String? = null
    private var numericScale = 1f
    private var originalAnimatorScale = 1f
    private var originalFramePause = false
    private var originalFrameDelay = Duration.ZERO

    @Before fun setUp() {
        originalFramePause = ShadowChoreographer.isPaused()
        originalFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = RuntimeEnvironment.getApplication()
        originalScale = Settings.Global.getString(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        numericScale = Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        originalAnimatorScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float
        setScale(1f)
        // Focus an empty window before mounting any frame-producing control.
        controller = Robolectric.buildActivity(Activity::class.java)
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(true)
        }
        val decor = controller.get().window.decorView
        assertTrue(decor.isAttachedToWindow && decor.hasWindowFocus())
        assertEquals(View.VISIBLE, decor.windowVisibility)
        owner = TestOwner()
        owner.registry.currentState = Lifecycle.State.STARTED
        viewport = FrameLayout(controller.get()).apply { clipChildren = true }
        controller.get().setContentView(viewport, ViewGroup.LayoutParams(200, 100))
        host = ValidationItemTransition(controller.get(), owner)
        viewport.addView(host, FrameLayout.LayoutParams(200, 400))
        layout()
    }

    @After fun tearDown() {
        try {
            try {
                if (::host.isInitialized) host.close()
            } finally {
                if (::controller.isInitialized) controller.pause().stop().destroy()
            }
        } finally {
            val resolver = RuntimeEnvironment.getApplication().contentResolver
            try { Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, numericScale) }
            finally {
                try { Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale) }
                finally {
                    try {
                        setPlatformScale(originalAnimatorScale)
                    } finally {
                        try {
                            // Owners are retired before delivering only current-time observer work.
                            resolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), null)
                            shadowOf(Looper.getMainLooper()).idle()
                        } finally {
                            try { ShadowChoreographer.setFrameDelay(originalFrameDelay) }
                            finally { ShadowChoreographer.setPaused(originalFramePause) }
                        }
                    }
                }
            }
        }
    }

    @Test fun snapshotIsViewportBoundedAndOldAuthorityDetachesBeforeReplacementMounts() {
        val old = show(ValidationItemKey.OAUTH, "old")
        viewport.scrollTo(0, 80)
        val visible = Rect()
        assertTrue(old.getLocalVisibleRect(visible))
        assertTrue(visible.height() < old.height)
        attachmentEvents.clear()
        val replacement = show(ValidationItemKey.LOADING, "new")
        val ghost = ghosts().single()
        val bitmap = (ghost.drawable as BitmapDrawable).bitmap
        assertEquals(visible.width(), bitmap.width)
        assertEquals(visible.height(), bitmap.height)
        assertEquals(visible.top, (ghost.layoutParams as FrameLayout.LayoutParams).topMargin)
        assertEquals(listOf("old:detach", "new:attach"), attachmentEvents)
        assertNull(old.parent)
        assertFalse(old.active)
        assertTrue(replacement.active)
        assertFalse(ghost.isEnabled)
        assertFalse(ghost.isClickable)
        assertFalse(ghost.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, ghost.importantForAccessibility)
        host.close()
        assertTrue(bitmap.isRecycled)
        assertFalse(replacement.active)
    }

    @Test fun returningKeyKeepsSampledAlphaAndRecyclesSupersededDrawing() {
        show(ValidationItemKey.LOADING, "first")
        val error = show(ValidationItemKey.ERROR, "error")
        advance(80)
        val oldLoading = ghosts().single()
        val bitmap = (oldLoading.drawable as BitmapDrawable).bitmap
        val previousAlpha = oldLoading.alpha
        assertTrue(previousAlpha > 0f && previousAlpha < 1f)
        val returning = show(ValidationItemKey.LOADING, "return")
        assertEquals(previousAlpha, returning.alpha, 0.0001f)
        assertTrue(bitmap.isRecycled)
        assertFalse(error.active)
        val retained = ghosts().map { (it.drawable as BitmapDrawable).bitmap }
        advance(3000)
        assertEquals(1f, returning.alpha, 0.001f)
        assertTrue(ghosts().isEmpty())
        assertTrue(retained.all { it.isRecycled })
    }

    @Test fun stopDetachAndConfigurationRetireDrawingsWithoutDestroyingReusableHost() {
        show(ValidationItemKey.LOADING, "first")
        var current = show(ValidationItemKey.ERROR, "error")
        var bitmap = (ghosts().single().drawable as BitmapDrawable).bitmap
        owner.registry.currentState = Lifecycle.State.CREATED
        assertTrue(bitmap.isRecycled)
        assertEquals(1f, current.alpha, 0f)
        owner.registry.currentState = Lifecycle.State.STARTED

        current = show(ValidationItemKey.SUCCESS, "success")
        bitmap = (ghosts().single().drawable as BitmapDrawable).bitmap
        viewport.removeView(host)
        assertTrue(bitmap.isRecycled)
        assertEquals(1f, current.alpha, 0f)
        viewport.addView(host, FrameLayout.LayoutParams(200, 400))
        layout()
        assertTrue(current.active)

        current = show(ValidationItemKey.ERROR, "changed")
        bitmap = (ghosts().single().drawable as BitmapDrawable).bitmap
        host.dispatchConfigurationChanged(Configuration(controller.get().resources.configuration))
        assertTrue(bitmap.isRecycled)
        assertEquals(1f, current.alpha, 0f)
        assertTrue(ghosts().isEmpty())
        host.close()
        host.close()
        assertEquals(0, host.childCount)
        assertFalse(current.active)
    }

    @Test fun zeroSystemScaleAndFullyClippedContentSkipCosmeticCapture() {
        show(ValidationItemKey.LOADING, "first")
        setScale(0f)
        val immediate = show(ValidationItemKey.ERROR, "error")
        assertEquals(1f, immediate.alpha, 0f)
        assertTrue(ghosts().isEmpty())
        setScale(1f)
        viewport.scrollTo(0, 500)
        val clipped = show(ValidationItemKey.SUCCESS, "success")
        assertEquals(1f, clipped.alpha, 0f)
        assertTrue(ghosts().isEmpty())
    }

    @Test fun sameKeyReplacementDoesNotRestartAnAppearanceSpring() {
        show(ValidationItemKey.LOADING, "first")
        show(ValidationItemKey.ERROR, "error")
        advance(80)
        val firstAlpha = host.getChildAt(0).alpha
        val previousGhost = ghosts().single()
        val replacement = show(ValidationItemKey.ERROR, "updated-error")
        assertEquals(firstAlpha, replacement.alpha, 0f)
        assertEquals(listOf(previousGhost), ghosts())
        advance(3000)
        assertEquals(1f, replacement.alpha, 0f)
        assertTrue(ghosts().isEmpty())
    }

    @Test fun drawingFailureFallsBackToReplacementWithoutRetainingOldAuthority() {
        val old = show(ValidationItemKey.OAUTH, "old")
        old.failDrawing = true
        val replacement = show(ValidationItemKey.LOADING, "new")
        assertTrue(old.captureAttempted)
        assertNull(old.parent)
        assertFalse(old.active)
        assertTrue(replacement.active)
        assertTrue(ghosts().isEmpty())
        assertEquals(1f, replacement.alpha, 0f)
    }

    private fun show(key: ValidationItemKey, name: String): TrackingView =
        TrackingView(name).also { host.replace(key, it); layout() }

    private fun layout() {
        viewport.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        viewport.layout(0, 0, 200, 100)
    }

    private fun ghosts() = (0 until host.childCount).map(host::getChildAt).filterIsInstance<ImageView>()
    private fun advance(milliseconds: Long) {
        // A paused display receiver emits at most one vsync per clock tick.
        val main = shadowOf(Looper.getMainLooper())
        var remaining = milliseconds
        while (remaining > 0) {
            val step = minOf(remaining, 16L)
            main.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals(200, viewport.width)
        assertEquals(100, viewport.height)
        assertEquals(400, host.height)
    }

    private fun setScale(value: Float) {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value))
        setPlatformScale(value)
        app.contentResolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), null)
        // Called before mounting or with settled items in the zero-scale case; do not advance frame time.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(value, readCachedAnimatorDurationScale(app), 0f)
        assertEquals(value != 0f, ValueAnimator.areAnimatorsEnabled())
    }

    private fun setPlatformScale(value: Float) {
        ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE).invoke(null, value)
    }

    private inner class TrackingView(private val name: String) : View(controller.get()) {
        var failDrawing = false
        var captureAttempted = false
        override fun draw(canvas: Canvas) {
            if (failDrawing) {
                captureAttempted = true
                throw OutOfMemoryError("Synthetic transition capture failure")
            }
            super.draw(canvas)
        }
        var active = false
            private set
        init { setBackgroundColor(Color.BLUE) }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            active = true
            attachmentEvents += "$name:attach"
        }
        override fun onDetachedFromWindow() {
            active = false
            attachmentEvents += "$name:detach"
            super.onDetachedFromWindow()
        }
    }

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle = registry
    }
}
