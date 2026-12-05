package app.smallthings.email.legacy.ui.fab

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeComposeButtonMotionTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var button: NativeComposeButton
    private var originalScale: String? = null
    private var numericScale = 1f

    @Before fun setUp() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        originalScale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        numericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertTrue(ValueAnimator.areAnimatorsEnabled())
        controller = Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true)
        button = NativeComposeButton(controller.get())
        controller.get().setContentView(button)
        button.measure(View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(168, View.MeasureSpec.EXACTLY))
        button.layout(0, 0, 168, 168)
        controller.windowFocusChanged(true)
    }

    @After fun tearDown() {
        try {
            if (::button.isInitialized) button.close()
            if (::controller.isInitialized) controller.pause().stop().destroy()
        } finally {
            val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
            try { Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, numericScale) }
            finally { Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale) }
        }
    }

    @Test fun editGlyphAndAccessibleCaptionActivateTheAttachedActionOnlyOnce() {
        val action = button.getChildAt(0) as org.smallthingz.ui.ToolbarIconAction
        val density = button.resources.displayMetrics.density
        assertEquals(Math.round(56f * density), action.measuredWidth)
        assertEquals(Math.round(24f * density), action.width - action.paddingLeft - action.paddingRight)
        assertTrue(action.drawable != null)
        button.contentDescription = "Compose fixture"
        assertEquals("Compose fixture", action.createAccessibilityNodeInfo().contentDescription)
        var calls = 0
        button.setOnClickListener { calls++ }
        assertTrue(action.performClick())
        button.isEnabled = false
        assertFalse(action.performClick())
        button.isEnabled = true
        button.close()
        assertFalse(action.performClick())
        assertEquals(1, calls)
    }

    @Test fun focusLossSettlesTheRequestedHiddenPosition() {
        button.moveToOffset(190f, animate = true)
        assertTrue(button.translationY < 190f)
        controller.windowFocusChanged(false)
        assertEquals(190f, button.translationY, 0f)
        controller.windowFocusChanged(true)
        assertEquals(190f, button.translationY, 0f)
    }

    @Test fun rapidDirectionChangeKeepsTheNewestDestinationOnCancellation() {
        button.moveToOffset(190f, animate = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        button.moveToOffset(0f, animate = true)
        button.cancelPendingInputEvents()
        assertEquals(0f, button.translationY, 0f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(0f, button.translationY, 0f)
    }

    @Test fun disabledSystemAnimationsSetTheFinalPositionImmediately() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        button.moveToOffset(190f, animate = true)
        assertEquals(190f, button.translationY, 0f)
        button.moveToOffset(0f, animate = true)
        assertEquals(0f, button.translationY, 0f)
    }
}
