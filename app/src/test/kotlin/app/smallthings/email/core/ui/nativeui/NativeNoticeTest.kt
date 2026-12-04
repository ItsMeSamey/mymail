package app.smallthings.email.core.ui.nativeui

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.activity.DeleteUndoNotice
import app.smallthings.email.legacy.activity.DeleteUndoViewModel
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.controller.UiMessageDeletion
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeNoticeTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Activity>
    private lateinit var anchor: FrameLayout
    private lateinit var content: FrameLayout
    private val notices = mutableListOf<NativeNotice>()
    private var originalScale: String? = null
    private var numericScale = 1f
    private var originalFramePause = false
    private var originalFrameDelay = Duration.ZERO

    @Before fun setUp() {
        // PAUSED LooperMode alone still allows each requested vsync to advance virtual time.
        // Own the test clock so layout/focus callbacks cannot consume timeout or entrance time.
        originalFramePause = ShadowChoreographer.isPaused()
        originalFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = ApplicationProvider.getApplicationContext<Application>()
        val resolver = app.contentResolver
        originalScale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        numericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertTrue(Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f))
        assertFalse(ValueAnimator.areAnimatorsEnabled())
        assertEquals(0f, readCachedAnimatorDurationScale(app), 0f)
        controller = Robolectric.buildActivity(Activity::class.java)
        // Finish the empty window's traversal/focus queue before freezing the motion clock.
        val bootstrapPaused = ShadowChoreographer.isPaused()
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(bootstrapPaused)
        }
        val decor = controller.get().window.decorView
        assertTrue("Activity window must attach", decor.isAttachedToWindow)
        assertTrue("Activity window must be shown", decor.isShown)
        assertEquals("Activity window must be visible", View.VISIBLE, decor.windowVisibility)
        assertTrue("Activity window must have real focus", decor.hasWindowFocus())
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
            finally {
                try { Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale) }
                finally {
                    ShadowChoreographer.setFrameDelay(originalFrameDelay)
                    ShadowChoreographer.setPaused(originalFramePause)
                }
            }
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

    @Test fun initiallyUnfocusedNoticeStartsFullTimeoutOnlyAfterFocusReturns() {
        val reasons = mutableListOf<Int>()
        focusWindow(false)
        // Deliver any pending root traversal before a timed notice exists.
        idleFor(Duration.ofMillis(16))
        assertFalse("Window must already be unfocused before publication", content.hasWindowFocus())

        val notice = notice(NativeNotice.LENGTH_SHORT).addCallback(callback(reasons))
        notice.show()
        layout()
        assertFalse(notice.view.hasWindowFocus())
        assertFalse(notice.view.acceptsNativeInput)
        idleFor(Duration.ofSeconds(10))
        assertSame(content, notice.view.parent)
        assertTrue(reasons.isEmpty())
        assertFalse(notice.view.hasWindowFocus())

        focusWindow(true)
        assertTrue("Verify real focus before measuring the resumed timeout", notice.view.hasWindowFocus())
        idleFor(Duration.ofMillis(1499))
        assertSame(content, notice.view.parent)
        assertTrue(notice.view.acceptsNativeInput)
        assertTrue(reasons.isEmpty())
        idleFor(Duration.ofMillis(1))
        assertNull(notice.view.parent)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_TIMEOUT), reasons)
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
        // Initial, non-directional focus must still allow an unattended action to expire.
        assertTrue(button.requestFocusFromTouch())
        idleFor(Duration.ofMillis(1499))
        assertNotNull(notice.view.parent)
        idleFor(Duration.ofMillis(1))
        assertNull(notice.view.parent)
        button.performClick()
        notice.dismiss()
        assertEquals(0, actions)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_TIMEOUT), reasons)
    }

    @Test fun attachedWindowTabsBetweenTwoStandardButtons() {
        val first = prepareKeyboardSibling()
        val second = Button(controller.get()).apply { text = "Open" }
        content.addView(second, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM))
        idleFor(Duration.ofMillis(64))
        tabBetweenButtons(first, second, explicitOrder = true)
        assertTrue(second.isFocused)
    }

    @Test fun keyboardFocusKeepsUndoAvailableForEnter() {
        val reasons = mutableListOf<Int>()
        var actions = 0
        val sibling = prepareKeyboardSibling()
        val notice = notice(5000).setAction("Undo") { actions++ }.addCallback(callback(reasons))
        notice.show()
        idleFor(Duration.ofMillis(64))
        tabBetweenButtons(sibling, findButton(notice.view))
        idleFor(Duration.ofSeconds(6))
        assertTrue("Undo disappeared after Tab; dismissals=$reasons", notice.view.acceptsNativeInput)
        val window = controller.get().window.decorView
        assertTrue(window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        idleFor(Duration.ofSeconds(6))
        assertEquals(1, actions)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_ACTION), reasons)
    }

    @Test fun holdingEnterOnInitiallyFocusedUndoDoesNotRaceTheDeadline() {
        val reasons = mutableListOf<Int>()
        var actions = 0
        val notice = notice(5000).setAction("Undo") { actions++ }.addCallback(callback(reasons))
        notice.show()
        layout()
        assertTrue(findButton(notice.view).requestFocusFromTouch())
        idleFor(Duration.ofMillis(4999))
        val window = controller.get().window.decorView
        assertTrue(window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        idleFor(Duration.ofMillis(200))
        assertTrue(window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        assertEquals(1, actions)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_ACTION), reasons)
    }

    @Test fun movingKeyboardFocusOffUndoResumesTheRemainingTime() {
        val reasons = mutableListOf<Int>()
        val sibling = prepareKeyboardSibling()
        val notice = notice(5000).setAction("Undo") { error("Timeout activated Undo") }.addCallback(callback(reasons))
        notice.show()
        idleFor(Duration.ofMillis(64))
        idleFor(Duration.ofMillis(3936))
        tabBetweenButtons(sibling, findButton(notice.view))
        idleFor(Duration.ofSeconds(6))
        assertTrue("Undo disappeared after Tab; dismissals=$reasons", notice.view.acceptsNativeInput)
        assertTrue(sibling.requestFocus())
        // Four seconds elapsed before Tab; up to four 32ms key sequences may precede focus.
        idleFor(Duration.ofMillis(850))
        assertTrue(reasons.isEmpty())
        idleFor(Duration.ofMillis(150))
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

    @Test fun heldEnterOnDeleteUndoReleasesTheStagedDeletionExactlyOnce() {
        verifyHeldDeleteUndoKey(cancel = false)
    }

    @Test fun cancelledEnterOnDeleteUndoResumesTheRemainingCommitTime() {
        verifyHeldDeleteUndoKey(cancel = true)
    }

    private fun verifyHeldDeleteUndoKey(cancel: Boolean) {
        val model = DeleteUndoViewModel()
        val account = AccountIdFactory.create()
        val row = UiDeleteRow(MessageReference(account, 5L, "synthetic-key"), 17L, 0L)
        val submitted = mutableListOf<Long>()
        var releases = 0
        model.add(UiMessageDeletion(setOf(row), false, { releases++ }) { selected, done ->
            submitted += selected.map { it.databaseId }
            done(0)
        })
        val owner = DeleteUndoNotice(anchor, model)
        try {
            owner.show()
            layout()
            val button = findButton(content)
            assertTrue(button.requestFocusFromTouch())
            val decor = controller.get().window.decorView
            assertSame(button, decor.findFocus())
            idleFor(Duration.ofMillis(4900))
            val down = android.os.SystemClock.uptimeMillis()
            assertTrue(decor.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)))
            idleFor(Duration.ofMillis(200))
            assertTrue("A held, accepted press must keep the deletion pending", model.current != null)
            assertTrue(submitted.isEmpty())
            assertEquals(0, releases)
            val flags = if (cancel) KeyEvent.FLAG_CANCELED else 0
            assertTrue(decor.dispatchKeyEvent(KeyEvent(down, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_ENTER, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags)))
            if (cancel) {
                idleFor(Duration.ofMillis(99))
                assertTrue(submitted.isEmpty())
                assertEquals(0, releases)
                idleFor(Duration.ofMillis(1))
            }
            assertNull(model.current)
            idleFor(Duration.ofSeconds(6))
            assertEquals(if (cancel) listOf(17L) else emptyList(), submitted)
            assertEquals(1, releases)
        } finally {
            owner.detach()
        }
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
        idleFor(Duration.ofSeconds(10))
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
        idleFor(Duration.ofMillis(1000))
        val now = android.os.SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
        try { notice.view.dispatchTouchEvent(down) } finally { down.recycle() }
        idleFor(Duration.ofSeconds(10))
        assertNotNull(notice.view.parent)
        val up = MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 8f, 8f, 0)
        try { notice.view.dispatchTouchEvent(up) } finally { up.recycle() }
        idleFor(Duration.ofMillis(499))
        assertNotNull(notice.view.parent)
        idleFor(Duration.ofMillis(1))
        assertNull(notice.view.parent)
    }

    @Test fun enabledMotionEntersAndReachesItsRestingPosition() {
        enableMotion()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        assertTrue(notice.view.translationY > 0f)
        assertTrue(notice.view.alpha < 1f)
        idleFor(Duration.ofMillis(500))
        assertEquals(0f, notice.view.translationY, 0.001f)
        assertEquals(1f, notice.view.alpha, 0.001f)
    }

    @Test fun animatedDismissalRevokesActionsBeforeItsVisualSurfaceLeaves() {
        enableMotion()
        var actions = 0
        val reasons = mutableListOf<Int>()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE).setAction("Undo") { actions++ }
            .addCallback(callback(reasons))
        notice.show()
        layout()
        idleFor(Duration.ofMillis(500))
        notice.dismiss()
        assertNotNull(notice.view.parent)
        assertFalse(notice.view.acceptsNativeInput)
        findButton(notice.view).performClick()
        assertEquals(0, actions)
        assertEquals(listOf(NativeNotice.Callback.DISMISS_EVENT_MANUAL), reasons)
        idleFor(Duration.ofMillis(500))
        assertNull(notice.view.parent)
        assertEquals(1, reasons.size)
    }

    @Test fun newerNoticeRemovesAnInertExitWithoutWaitingForItsAnimation() {
        enableMotion()
        val first = notice(NativeNotice.LENGTH_INDEFINITE)
        first.show()
        layout()
        first.dismiss()
        val second = notice(NativeNotice.LENGTH_INDEFINITE)
        second.show()
        layout()
        assertNull(first.view.parent)
        assertSame(content, second.view.parent)
        idleFor(Duration.ofMillis(500))
        assertSame(content, second.view.parent)
        assertEquals(1, (0 until content.childCount).count { content.getChildAt(it) is NativeNoticeHost })
    }

    @Test fun focusLossFinishesAnInertExitAndDoesNotLeaveAnAttachedSurface() {
        enableMotion()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        notice.dismiss()
        loseWindowFocusBeforeMotionCompletes()
        assertNull(notice.view.parent)
    }

    @Test fun cancelledSwipeReturnsInsteadOfSnappingAndFocusLossSettlesIt() {
        enableMotion()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        idleFor(Duration.ofMillis(500))
        val now = android.os.SystemClock.uptimeMillis()
        fun event(action: Int, x: Float): MotionEvent = MotionEvent.obtain(now, now, action, x, 8f, 0)
        event(MotionEvent.ACTION_DOWN, 8f).also { notice.view.onInterceptTouchEvent(it); it.recycle() }
        event(MotionEvent.ACTION_MOVE, 88f).also {
            assertTrue(notice.view.onInterceptTouchEvent(it))
            notice.view.onTouchEvent(it)
            it.recycle()
        }
        event(MotionEvent.ACTION_CANCEL, 88f).also { notice.view.onTouchEvent(it); it.recycle() }
        assertTrue(notice.view.translationX > 0f)
        loseWindowFocusBeforeMotionCompletes()
        assertEquals(0f, notice.view.translationX, 0f)
        assertEquals(1f, notice.view.alpha, 0f)
        assertNotNull(notice.view.parent)
    }

    @Test fun interruptedReturnDoesNotStealVerticalChildInputAndResumesOnChildUp() {
        enableMotion()
        val notice = notice(NativeNotice.LENGTH_INDEFINITE)
        notice.show()
        layout()
        idleFor(Duration.ofMillis(500))
        val childEvents = mutableListOf<Int>()
        val consumer = View(controller.get()).apply {
            setOnTouchListener { _, event -> childEvents += event.actionMasked; true }
        }
        notice.view.addView(consumer, FrameLayout.LayoutParams(200, 120))
        layout()
        val now = android.os.SystemClock.uptimeMillis()
        fun dispatch(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try { assertTrue(notice.view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        // Represents the visible midway position when a second gesture interrupts a return.
        notice.view.translationX = 80f
        dispatch(MotionEvent.ACTION_DOWN, 100f, 30f)
        dispatch(MotionEvent.ACTION_MOVE, 101f, 60f)
        dispatch(MotionEvent.ACTION_UP, 101f, 60f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), childEvents)
        assertTrue(notice.view.translationX > 0f)
        idleFor(Duration.ofMillis(500))
        assertEquals(0f, notice.view.translationX, 0.001f)
        assertEquals(1f, notice.view.alpha, 0.001f)
    }

    @Test fun focusInterruptionCompletesEntranceButKeepsTimeoutPausedUntilReturn() {
        enableMotion()
        val notice = notice(NativeNotice.LENGTH_SHORT)
        notice.show()
        layout()
        focusWindow(false)
        idleFor(Duration.ofSeconds(10))
        assertNotNull(notice.view.parent)
        focusWindow(true)
        idleFor(Duration.ofMillis(1499))
        assertTrue(notice.view.acceptsNativeInput)
        idleFor(Duration.ofMillis(1))
        assertFalse(notice.view.acceptsNativeInput)
        idleFor(Duration.ofMillis(500))
        assertNull(notice.view.parent)
    }

    @Test
    fun deleteNoticeRebindAndRapidSelectionKeepOneCurrentUndoAndTimeoutCommitsOnce() {
        val model = DeleteUndoViewModel()
        val account = AccountIdFactory.create()
        val released = mutableListOf<Long>()
        val committed = mutableListOf<Long>()
        fun add(id: Long, outbox: Boolean = false, overlap: Long? = null) {
            val rows = listOfNotNull(id, overlap).mapTo(mutableSetOf()) {
                UiDeleteRow(MessageReference(account, 5L, "synthetic-$it"), it, 0L)
            }
            model.add(UiMessageDeletion(rows, outbox, { released += id }) { selected, done ->
                committed += selected.map { it.databaseId }
                done(0)
            })
        }

        val old = DeleteUndoNotice(anchor, model)
        add(1)
        old.show()
        layout()
        val oldButton = findButton(content)
        old.detach()
        model.hostStopped(changingConfigurations = true)
        val current = DeleteUndoNotice(anchor, model)
        current.show()
        add(2)
        current.show()
        layout()
        oldButton.performClick()
        assertTrue(released.isEmpty())
        findButton(content).performClick()
        assertEquals(listOf(1L, 2L), released)
        assertTrue(committed.isEmpty())

        add(3)
        add(5, overlap = 3)
        assertEquals(2, model.current?.count)
        current.show()
        layout()
        idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(3L, 5L), committed)
        assertEquals(listOf(1L, 2L, 3L, 5L), released)
        idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(3L, 5L), committed)
        assertNull(model.current)
        add(4, outbox = true)
        current.show()
        current.detach()
        model.hostStopped(changingConfigurations = true)
        assertNotNull(model.current)
        model.hostStopped(changingConfigurations = false)
        assertNull(model.current)
        idleFor(Duration.ofSeconds(6))
        assertEquals(listOf(3L, 5L), committed)
        assertEquals(listOf(1L, 2L, 3L, 5L, 4L), released)
        current.detach()
    }

    @Test
    fun onlyExplicitUndoRestoresAPausedOutboxDelivery() {
        val store = androidx.lifecycle.ViewModelStore()
        val owner = object : androidx.lifecycle.ViewModelStoreOwner { override val viewModelStore = store }
        val model = androidx.lifecycle.ViewModelProvider(owner, androidx.lifecycle.ViewModelProvider.NewInstanceFactory())[
            DeleteUndoViewModel::class.java
        ]
        val account = AccountIdFactory.create()
        val released = mutableListOf<Long>()
        val delivery = mutableListOf<Pair<Long, Boolean>>()
        val notice = DeleteUndoNotice(anchor, model)
        fun stage(id: Long) {
            val row = UiDeleteRow(MessageReference(account, 5L, "synthetic-$id"), id, 0L)
            model.add(UiMessageDeletion(setOf(row), true, release = { released += id },
                releaseDelivery = { restore, done ->
                    delivery += id to restore
                    done(0)
                },
            ) { _, _ -> error("A hidden or explicitly undone row must not commit") })
            notice.show()
        }
        try {
            stage(1)
            notice.setChooserVisible(true)
            stage(2)
            notice.setChooserVisible(false)
            stage(3)
            notice.detach()
            model.hostStopped(changingConfigurations = false)
            stage(4)
            notice.detach()
            model.hostStopped(changingConfigurations = true)
            assertEquals(listOf(1L to false, 2L to false, 3L to false), delivery)
            notice.show()
            layout()
            findButton(content).performClick()
            stage(5)
            notice.detach()
            store.clear()
            idleFor(Duration.ofSeconds(6))
            assertEquals(listOf(1L to false, 2L to false, 3L to false, 4L to true, 5L to false), delivery)
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L), released)
        } finally {
            notice.detach()
            store.clear()
        }
    }

    private fun idleFor(duration: Duration) {
        val millis = duration.toMillis()
        require(duration == Duration.ofMillis(millis))
        require(millis >= 0)
        val before = android.os.SystemClock.uptimeMillis()
        val looper = shadowOf(Looper.getMainLooper())
        var remaining = millis
        if (remaining == 0L) looper.idleFor(Duration.ZERO)
        // Paused vsync needs each frame opportunity, not one jump to the final timestamp.
        while (remaining > 0) {
            val step = minOf(16L, remaining)
            looper.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("Frame stepping must preserve requested elapsed time",
            millis, android.os.SystemClock.uptimeMillis() - before)
    }

    private fun enableMotion() {
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        assertTrue(Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f))
        assertTrue(ValueAnimator.areAnimatorsEnabled())
    }

    private fun notice(duration: Int) = NativeNotice.make(anchor, "Synthetic notice", duration).also(notices::add)

    private fun callback(reasons: MutableList<Int>) = object : NativeNotice.Callback() {
        override fun onDismissed(notice: NativeNotice, event: Int) { reasons += event }
    }

    private fun layout() {
        val beforeLayout = android.os.SystemClock.uptimeMillis()
        val beforeFocus = content.hasWindowFocus()
        shadowOf(Looper.getMainLooper()).idle()
        content.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY))
        content.layout(0, 0, 1080, 1800)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(anchor.isAttachedToWindow)
        assertEquals("Layout must preserve existing window focus", beforeFocus, content.hasWindowFocus())
        assertEquals("Layout must not consume the notice timeout", beforeLayout, android.os.SystemClock.uptimeMillis())
    }

    private fun loseWindowFocusBeforeMotionCompletes() {
        val before = android.os.SystemClock.uptimeMillis()
        val decor = controller.get().window.decorView
        focusWindow(false)
        // API 28 posts focus behind any pending traversal barrier.
        if (decor.hasWindowFocus()) idleFor(Duration.ofMillis(16))
        assertFalse("Real window focus loss must be delivered", decor.hasWindowFocus())
        assertTrue("Focus loss must settle before normal 190ms motion completion",
            android.os.SystemClock.uptimeMillis() - before <= 16L)
    }

    private fun focusWindow(focused: Boolean) {
        val beforeFocus = android.os.SystemClock.uptimeMillis()
        controller.windowFocusChanged(focused)
        assertEquals("Focus dispatch must not consume the notice timeout", beforeFocus, android.os.SystemClock.uptimeMillis())
    }

    private fun prepareKeyboardSibling(): Button {
        val sibling = Button(controller.get()).apply {
            id = View.generateViewId()
            text = "Messages"
        }
        anchor.addView(sibling)
        // Finish the real window traversal before starting the notice timeout.
        idleFor(Duration.ofMillis(64))
        assertTrue(sibling.requestFocusFromTouch())
        idleFor(Duration.ofMillis(32))
        assertSame(sibling, controller.get().window.decorView.findFocus())
        return sibling
    }

    private fun tabBetweenButtons(sibling: Button, button: View, explicitOrder: Boolean = false) {
        if (explicitOrder) {
            button.id = View.generateViewId()
            sibling.nextFocusForwardId = button.id
        }
        val decor = controller.get().window.decorView
        assertSame(sibling, decor.findFocus())
        val inputs = mutableListOf<String>()
        val keys = View.OnKeyListener { view, _, event ->
            inputs += "${view.javaClass.simpleName} key=${event.action}"
            false
        }
        val focus = ViewTreeObserver.OnGlobalFocusChangeListener { old, next ->
            inputs += "focus ${old?.javaClass?.simpleName} -> ${next?.javaClass?.simpleName}"
        }
        sibling.setOnKeyListener(keys)
        button.setOnKeyListener(keys)
        decor.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
        try {
            val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
            repeat(4) {
                if (decor.findFocus() === button) return
                val downTime = SystemClock.uptimeMillis()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val event = KeyEvent(downTime, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_TAB, 0,
                        0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
                    ReflectionHelpers.callInstanceMethod<Unit>(root, "dispatchInputEvent",
                        ReflectionHelpers.ClassParameter.from(InputEvent::class.java, event))
                    idleFor(Duration.ofMillis(16))
                }
            }
            assertSame("Tab traversal: touch=${decor.isInTouchMode}, next=${sibling.focusSearch(View.FOCUS_FORWARD)}, " +
                "window=${decor.hasWindowFocus()}, events=$inputs", button, decor.findFocus())
        } finally {
            decor.viewTreeObserver.removeOnGlobalFocusChangeListener(focus)
            button.setOnKeyListener(null)
            sibling.setOnKeyListener(null)
        }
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
