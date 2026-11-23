package app.smallthings.email.core.ui.nativeui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeNoticeTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var anchor: FrameLayout
    private lateinit var content: FrameLayout
    private val notices = mutableListOf<NativeNotice>()
    private var originalScale: String? = null
    private var numericScale = 1f

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val resolver = app.contentResolver
        originalScale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        numericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertTrue(Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f))
        assertFalse(ValueAnimator.areAnimatorsEnabled())
        assertEquals(0f, readCachedAnimatorDurationScale(app), 0f)
        controller = Robolectric.buildActivity(Activity::class.java)
        controller.setup().visible().windowFocusChanged(true)
        content = controller.get().findViewById(android.R.id.content)
        anchor = FrameLayout(controller.get())
        content.addView(anchor, FrameLayout.LayoutParams(-1, -2))
        layout()
    }

    @After fun tearDown() {
        try {
            notices.forEach(NativeNotice::dismiss)
            if (::controller.isInitialized) controller.pause().stop().destroy()
        } finally {
            val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
            try { Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, numericScale) }
            finally { Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale) }
        }
    }

    @Test fun noticeOutlivesTheRequestingBannerVisibilityAndHasIndependentWindowHost() {
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        assertSame(content, notice.view.parent)
        anchor.visibility = View.GONE
        layout()
        assertTrue(notice.view.isShown)
        assertTrue(notice.view.height > 0)
        assertTrue(notice.view.isAttachedToWindow)
    }

    @Test fun shortTimeoutRetiresHandleAndCannotDispatchItsOldAction() {
        var actions = 0
        val reasons = mutableListOf<Int>()
        val notice = notice(NativeNotice.LENGTH_SHORT)
            .setAction("Undo") { actions++ }
            .addCallback(callback(reasons))
        notice.show()
        layout()
        val button = findButton(notice.view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1499))
        assertNotNull(notice.view.parent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertNull(notice.view.parent)
        button.performClick()
        notice.dismiss()
        assertEquals(0, actions)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_TIMEOUT), reasons)
    }

    @Test fun actionRunsOnceBeforeItsSingleDismissalCallback() {
        val events = mutableListOf<String>()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
            .setAction("Undo") { events += "action" }
            .addCallback(object : NativeNotice.Callback() {
                override fun onDismissed(notice: NativeNotice, event: Int) { events += "dismiss:$event" }
            })
        notice.show()
        layout()
        assertTrue(notice.view.acceptsNativeInput)
        val button = findButton(notice.view)
        assertTrue(button.performClick())
        button.performClick()
        notice.dismiss()
        assertEquals(listOf("action", "dismiss:" + NativeNotice.Callback.DISMISS_EVENT_ACTION), events)
        assertNull(notice.view.parent)
    }

    @Test fun replacementRetiresPreviousHandleWithoutExecutingItsAction() {
        var staleActions = 0
        val reasons = mutableListOf<Int>()
        val first = notice(NativeNotice.LENGTH_INDEFINITE).setAction("Undo") { staleActions++ }
            .addCallback(callback(reasons))
        first.show()
        layout()
        val oldButton = findButton(first.view)
        val second = notice(NativeNotice.LENGTH_INDEFINITE)
        second.show()
        layout()
        oldButton.performClick()
        assertNull(first.view.parent)
        assertSame(content, second.view.parent)
        assertEquals(1, (0 until content.childCount).count { content.getChildAt(it) is NativeNoticeHost })
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_CONSECUTIVE), reasons)
        assertEquals(0, staleActions)
    }

    @Test fun previousDismissalCanCancelIncomingNoticeBeforeItIsAttached() {
        lateinit var incoming: NativeNotice
        val first = notice(NativeNotice.LENGTH_INDEFINITE).addCallback(object : NativeNotice.Callback() {
            override fun onDismissed(notice: NativeNotice, event: Int) { incoming.dismiss() }
        })
        first.show()
        layout()
        incoming = notice(NativeNotice.LENGTH_INDEFINITE)
        incoming.show()
        assertNull(first.view.parent)
        assertNull(incoming.view.parent)
        assertEquals(0, (0 until content.childCount).count { content.getChildAt(it) is NativeNoticeHost })
    }

    @Test fun detachingAnchorRetiresNoticeAndCancelsScheduledTimeout() {
        val reasons = mutableListOf<Int>()
        val notice = notice(NativeNotice.LENGTH_SHORT).addCallback(callback(reasons))
        notice.show()
        layout()
        content.removeView(anchor)
        assertNull(notice.view.parent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_MANUAL), reasons)
    }

    @Test fun stoppedOwnerCannotActAndDestroyedOwnerRetiresVisibleNotice() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle = registry
        }
        owner.registry.currentState = Lifecycle.State.STARTED
        anchor.setViewTreeLifecycleOwner(owner)
        var actions = 0
        val notice = notice(NativeNotice.LENGTH_INDEFINITE).setAction("Open") { actions++ }
        notice.show()
        layout()
        assertTrue(notice.view.acceptsNativeInput)
        owner.registry.currentState = Lifecycle.State.CREATED
        findButton(notice.view).performClick()
        assertEquals(0, actions)
        owner.registry.currentState = Lifecycle.State.DESTROYED
        assertNull(notice.view.parent)
    }

    @Test fun parentPaddingConsumesInsetsBeforeNoticeMarginsAreAdded() {
        val insetHost = object : androidx.coordinatorlayout.widget.CoordinatorLayout(controller.get()) {
            override fun getWindowVisibleDisplayFrame(outRect: android.graphics.Rect) {
                val location = IntArray(2)
                getLocationOnScreen(location)
                outRect.set(location[0] + 20, location[1], location[0] + width - 20,
                    location[1] + height - 30)
            }
        }
        insetHost.setPadding(20, 0, 20, 30)
        content.removeView(anchor)
        content.addView(insetHost, FrameLayout.LayoutParams(200, 200))
        insetHost.addView(anchor, androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(-1, -2))
        layout()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        assertSame(insetHost, notice.view.parent)
        val margins = notice.view.layoutParams as ViewGroup.MarginLayoutParams
        assertEquals(notice.view.outerInsetPx, margins.leftMargin)
        assertEquals(notice.view.outerInsetPx, margins.rightMargin)
        assertEquals(notice.view.outerInsetPx, margins.bottomMargin)
    }

    @Test fun touchPausesRemainingTimeoutRatherThanResettingOrExpiringUnderFinger() {
        val notice = notice(NativeNotice.LENGTH_SHORT)
        notice.show()
        layout()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000))
        val now = android.os.SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
        try { notice.view.dispatchTouchEvent(down) } finally { down.recycle() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertNotNull(notice.view.parent)
        val up = MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 8f, 8f, 0)
        try { notice.view.dispatchTouchEvent(up) } finally { up.recycle() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499))
        assertNotNull(notice.view.parent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertNull(notice.view.parent)
    }

    private fun notice(duration: Int) = NativeNotice.make(anchor, "Synthetic notice", duration).also(notices::add)

    private fun callback(reasons: MutableList<Int>) = object : NativeNotice.Callback() {
        override fun onDismissed(notice: NativeNotice, event: Int) { reasons += event }
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idle()
        content.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY))
        content.layout(0, 0, 1080, 1800)
        controller.windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(anchor.isAttachedToWindow)
    }

    private fun findButton(view: View): NativeMaterialButtonView {
        if (view is NativeMaterialButtonView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val found = runCatching { findButton(view.getChildAt(index)) }.getOrNull()
                if (found != null) return found
            }
        }
        error("Native action was not constructed")
    }
}
