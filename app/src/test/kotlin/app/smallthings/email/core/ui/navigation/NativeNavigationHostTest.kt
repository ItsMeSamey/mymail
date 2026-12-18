package app.smallthings.email.core.ui.navigation

import android.content.Intent
import android.os.Looper
import androidx.activity.BackEventCompat
import java.time.Duration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** These tests recreate the Activity; no test injects or manually retains a ViewModel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeNavigationHostTest {
    @Test
    fun `only the mounted wizard visit can leave onboarding`() {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val host = activity.host
            host.navigate(NavigationHostTestActivity.WIZARD)
            val retired = activity.wizardBack
            host.navigate(NavigationHostTestActivity.DETAILS)
            retired()
            assertEquals(NavigationHostTestActivity.DETAILS, host.currentRoute)
            assertTrue(host.popBackStack())
            retired() // Same visit is visible again.
            assertEquals(NavigationHostTestActivity.FORM, host.currentRoute)
            host.navigate(NavigationHostTestActivity.WIZARD)
            retired() // Same route name, different visit.
            assertEquals(NavigationHostTestActivity.WIZARD, host.currentRoute)
            activity.wizardBack()
            assertEquals(NavigationHostTestActivity.FORM, host.currentRoute)
            assertEquals(0, activity.rootFinishCount)
        }
    }

    @Test
    @Config(sdk = [35])
    fun predictiveBackSeeksBothEdgesWithoutReactivatingTheCoveredFormAndRetiresStaleGestures() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NavigationHostTestActivity::class.java)
        Robolectric.buildActivity(NavigationHostTestActivity::class.java, intent).setup().visible().windowFocusChanged(true).use { controller ->
            val activity = controller.get()
            val host = activity.host
            val form = activity.editors.getValue(NavigationHostTestActivity.FORM)
            form.setText("saved draft")
            host.navigate(NavigationHostTestActivity.DETAILS)
            val details = activity.editors.getValue(NavigationHostTestActivity.DETAILS)
            val dispatcher = activity.onBackPressedDispatcher
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofMillis(350))
            assertTrue(details.requestFocus())
            for (edge in listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT)) {
                fun event(progress: Float) = BackEventCompat(0f, 10f, progress, edge)
                dispatcher.dispatchOnBackStarted(event(0f))
                dispatcher.dispatchOnBackProgressed(event(.25f))
                val first = details.translationX
                assertTrue(if (edge == BackEventCompat.EDGE_LEFT) first > 0 else first < 0)
                dispatcher.dispatchOnBackProgressed(event(.75f))
                assertTrue(kotlin.math.abs(details.translationX) > kotlin.math.abs(first))
                assertEquals(2, host.backStackSize)
                assertFalse(form.isAttachedToWindow)
                assertEquals(Lifecycle.State.CREATED, activity.owners.getValue(NavigationHostTestActivity.FORM).lifecycle.currentState)
                dispatcher.dispatchOnBackCancelled()
                assertEquals(0f, details.translationX)
                assertEquals(1f, details.alpha)
                assertTrue(details.hasFocus())
            }
            val start = BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT)
            dispatcher.dispatchOnBackStarted(start)
            host.saveState()
            dispatcher.onBackPressed()
            assertEquals(2, host.backStackSize)
            dispatcher.dispatchOnBackStarted(start)
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, .8f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
            assertEquals(1, host.backStackSize)
            assertTrue(form.isAttachedToWindow)
            assertEquals("saved draft", form.text.toString())
            assertEquals(0, activity.rootFinishCount)
        }
    }

    @Test
    @Config(sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun restoredAndResizedCoveredDestinationDrawsWithoutStartingItsOwner() {
        val state = android.os.Bundle()
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().use { first ->
            first.get().host.navigate(NavigationHostTestActivity.DETAILS)
            first.saveInstanceState(state)
        }
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup(state).visible().windowFocusChanged(true).use { second ->
            val activity = second.get()
            val host = activity.host
            val covered = activity.editors.getValue(NavigationHostTestActivity.FORM)
            val current = activity.editors.getValue(NavigationHostTestActivity.DETAILS)
            val coveredOwner = activity.owners.getValue(NavigationHostTestActivity.FORM)
            var coveredStarts = 0
            coveredOwner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) coveredStarts++
            })
            val blue = android.graphics.Color.BLUE
            covered.setBackgroundColor(blue)
            current.setBackgroundColor(android.graphics.Color.RED)
            val dispatcher = activity.onBackPressedDispatcher
            fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)
            fun drawFrame(width: Int, height: Int) {
                val exact = android.view.View.MeasureSpec.EXACTLY
                host.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, exact),
                    android.view.View.MeasureSpec.makeMeasureSpec(height, exact))
                host.layout(0, 0, width, height)
                val output = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    host.draw(android.graphics.Canvas(output))
                    // The translated foreground uncovers pixels at the left edge of the real covered View.
                    assertEquals(blue, output.getPixel(1, height / 2))
                } finally { output.recycle() }
                assertEquals(width, covered.width)
                assertEquals(height, covered.height)
                assertFalse(covered.isAttachedToWindow)
                assertEquals(Lifecycle.State.CREATED, coveredOwner.lifecycle.currentState)
                assertEquals(0, coveredStarts)
                assertTrue(current.alpha >= .75f)
            }
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(1f))
            drawFrame(320, 480)
            drawFrame(410, 360)
            dispatcher.dispatchOnBackCancelled()
            assertEquals(NavigationHostTestActivity.DETAILS, host.currentRoute)
            assertEquals(1f, current.alpha)
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(.75f))
            dispatcher.onBackPressed()
            assertEquals(NavigationHostTestActivity.FORM, host.currentRoute)
            assertEquals(1, host.backStackSize)
            assertEquals(1, coveredStarts)
            assertEquals(0, activity.rootFinishCount)
        }
    }

    @Test
    fun `activity recreation retains entry model and skips fallback start factory`() {
        val launchIntent = Intent(RuntimeEnvironment.getApplication(), NavigationHostTestActivity::class.java)
        Robolectric.buildActivity(NavigationHostTestActivity::class.java, launchIntent).setup().use { controller ->
            val originalActivity = controller.get()
            originalActivity.editors.getValue(NavigationHostTestActivity.FORM).setText("unfinished draft")
            val originalModel = originalActivity.models.getValue(NavigationHostTestActivity.FORM)
            val originalOwner = originalActivity.owners.getValue(NavigationHostTestActivity.FORM)
            // Restore must choose the saved entry without constructing this terminal fallback.
            launchIntent.putExtra(NavigationHostTestActivity.START_ROUTE, NavigationHostTestActivity.TERMINAL)

            controller.recreate()
            idleMain()

            val recreated = controller.get()
            assertEquals(NavigationHostTestActivity.TERMINAL,
                recreated.intent.getStringExtra(NavigationHostTestActivity.START_ROUTE))
            assertFalse(recreated.intent.getBooleanExtra(NavigationHostTestActivity.DEFER_RESTORE, false))
            assertNotSame(originalActivity, recreated)
            assertEquals(Lifecycle.State.DESTROYED, originalOwner.lifecycle.currentState)
            assertSame(originalModel, recreated.models.getValue(NavigationHostTestActivity.FORM))
            assertEquals("unfinished draft", originalModel.draft)
            assertEquals("unfinished draft", recreated.editors.getValue(NavigationHostTestActivity.FORM).text.toString())
            assertEquals(0, originalModel.clearCount)
            assertEquals(NavigationHostTestActivity.FORM, recreated.host.currentRoute)
            assertEquals(0, recreated.terminalFactoryCalls)
            assertEquals(0, recreated.terminalActions)
            assertEquals(0, recreated.rootFinishCount)
        }
    }

    @Test
    fun `nested host restores model and gives inner back stack priority`() {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().use { controller ->
            val originalActivity = controller.get()
            originalActivity.host.navigate(NavigationHostTestActivity.WIZARD)
            requireNotNull(originalActivity.nestedHost).navigate(NavigationHostTestActivity.STEP_TWO)
            originalActivity.editors.getValue(NavigationHostTestActivity.STEP_TWO).setText("nested draft")
            val firstStep = originalActivity.models.getValue(NavigationHostTestActivity.STEP_ONE)
            val secondStep = originalActivity.models.getValue(NavigationHostTestActivity.STEP_TWO)

            controller.recreate()
            idleMain()

            val recreated = controller.get()
            assertEquals(NavigationHostTestActivity.WIZARD, recreated.host.currentRoute)
            assertEquals(NavigationHostTestActivity.STEP_TWO, requireNotNull(recreated.nestedHost).currentRoute)
            assertSame(firstStep, recreated.models.getValue(NavigationHostTestActivity.STEP_ONE))
            assertSame(secondStep, recreated.models.getValue(NavigationHostTestActivity.STEP_TWO))
            assertEquals("nested draft", secondStep.draft)
            assertEquals(0, secondStep.clearCount)

            recreated.onBackPressedDispatcher.onBackPressed()
            idleMain()

            assertEquals(NavigationHostTestActivity.WIZARD, recreated.host.currentRoute)
            assertEquals(NavigationHostTestActivity.STEP_ONE, requireNotNull(recreated.nestedHost).currentRoute)
            assertEquals(1, secondStep.clearCount)
            assertEquals(0, firstStep.clearCount)
            assertEquals(0, recreated.rootFinishCount)

            recreated.onBackPressedDispatcher.onBackPressed()
            idleMain()

            assertEquals(NavigationHostTestActivity.FORM, recreated.host.currentRoute)
            assertEquals(1, secondStep.clearCount)
            assertEquals(1, firstStep.clearCount)
            assertEquals(0, recreated.rootFinishCount)
        }
    }

    @Test
    fun `pop clears removed entry once and permanent destroy clears remaining entry`() {
        lateinit var rootModel: NavigationDraftViewModel
        lateinit var detailModel: NavigationDraftViewModel
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            rootModel = activity.models.getValue(NavigationHostTestActivity.FORM)
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            detailModel = activity.models.getValue(NavigationHostTestActivity.DETAILS)

            assertTrue(activity.host.popBackStack())

            assertEquals(1, detailModel.clearCount)
            assertEquals(0, rootModel.clearCount)
            assertFalse(activity.host.popBackStack())
            assertEquals(1, detailModel.clearCount)
        }
        assertEquals(1, rootModel.clearCount)
        assertEquals(1, detailModel.clearCount)
    }

    @Test
    fun `deferred restore reconnects retained entry before fallback terminal can start`() {
        val launchIntent = Intent(RuntimeEnvironment.getApplication(), NavigationHostTestActivity::class.java)
        Robolectric.buildActivity(NavigationHostTestActivity::class.java, launchIntent).setup().use { controller ->
            val activity = controller.get()
            activity.editors.getValue(NavigationHostTestActivity.FORM).setText("deferred draft")
            val originalModel = activity.models.getValue(NavigationHostTestActivity.FORM)
            launchIntent.putExtra(NavigationHostTestActivity.DEFER_RESTORE, true)
            launchIntent.putExtra(NavigationHostTestActivity.START_ROUTE, NavigationHostTestActivity.TERMINAL)

            controller.recreate()
            idleMain()

            val recreated = controller.get()
            assertTrue(recreated.intent.getBooleanExtra(NavigationHostTestActivity.DEFER_RESTORE, false))
            assertEquals(NavigationHostTestActivity.TERMINAL,
                recreated.intent.getStringExtra(NavigationHostTestActivity.START_ROUTE))
            // The temporary fallback is built at CREATED, then replaced during onRestoreInstanceState.
            assertEquals(1, recreated.terminalFactoryCalls)
            assertEquals(0, recreated.terminalActions)
            assertEquals(0, recreated.rootFinishCount)
            assertSame(originalModel, recreated.models.getValue(NavigationHostTestActivity.FORM))
            assertEquals("deferred draft", originalModel.draft)
            assertEquals(0, originalModel.clearCount)
        }
    }

    @Test
    fun `synchronous start effect can navigate while host updates entry lifecycles`() {
        val intent = Intent(RuntimeEnvironment.getApplication(), NavigationHostTestActivity::class.java)
            .putExtra(NavigationHostTestActivity.NAVIGATE_ON_START, true)
        Robolectric.buildActivity(NavigationHostTestActivity::class.java, intent).setup().use { controller ->
            idleMain()
            val activity = controller.get()
            assertEquals(NavigationHostTestActivity.DETAILS, activity.host.currentRoute)
            assertEquals(2, activity.host.backStackSize)
            assertEquals(Lifecycle.State.CREATED, activity.owners.getValue(NavigationHostTestActivity.FORM).lifecycle.currentState)
            assertEquals(Lifecycle.State.RESUMED, activity.owners.getValue(NavigationHostTestActivity.DETAILS).lifecycle.currentState)
            assertEquals(0, activity.rootFinishCount)
        }
    }


    @Test
    fun `independently detached target restores its presentation before the first draw`() = withMotionScale(1f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val parent = android.widget.FrameLayout(activity)
            activity.setContentView(parent)
            val target = android.view.View(activity).apply { alpha = 0.75f; translationX = 8f }
            parent.addView(target)
            NativeRouteMotion().enter(target, forward = true, layoutDirection = parent.layoutDirection)
            assertEquals(0.75f, target.alpha, 0f)
            assertTrue(target.translationX > 8f)
            target.alpha = 0.6f
            parent.removeView(target)
            assertEquals(0.6f, target.alpha, 0f)
            assertEquals(8f, target.translationX, 0f)
        }
    }

    @Test
    fun `reader slide leaves its opacity under content ownership until it settles`() = withMotionScale(1f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val page = android.view.View(activity).apply { alpha = 0.75f; translationX = 8f }
            activity.setContentView(page)
            val motion = NativeRouteMotion()
            motion.enterReader(page, android.view.View.LAYOUT_DIRECTION_RTL)
            assertEquals(0.75f, page.alpha, 0f)
            assertEquals(8f - 12f * page.resources.displayMetrics.density, page.translationX, 0.001f)

            page.viewTreeObserver.dispatchOnPreDraw()
            page.alpha = 0.6f
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(0.6f, page.alpha, 0f)
            assertEquals(8f, page.translationX, 0f)
        }
    }

    @Test
    fun `popping multiple routes never restarts a skipped screen`() {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            activity.host.navigate(NavigationHostTestActivity.WIZARD)
            var skippedStarts = 0
            activity.owners.getValue(NavigationHostTestActivity.DETAILS).lifecycle
                .addObserver(LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_START) skippedStarts++
                })

            assertTrue(activity.host.popBackStack(NavigationHostTestActivity.FORM))
            assertEquals(NavigationHostTestActivity.FORM, activity.host.currentRoute)
            assertEquals(0, skippedStarts)
            assertEquals(1, activity.models.getValue(NavigationHostTestActivity.DETAILS).clearCount)
        }
    }

    @Test
    fun `forward and back move in opposite directions without retaining old active content`() = withMotionScale(1f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val first = activity.host.getChildAt(0)
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            val second = activity.host.getChildAt(0)
            assertTrue(second.translationX > 0f)
            assertEquals(1f, second.alpha, 0f)
            assertEquals(1, activity.host.childCount)
            assertEquals(Lifecycle.State.CREATED, activity.owners.getValue(NavigationHostTestActivity.FORM).lifecycle.currentState)
            assertTrue(activity.host.popBackStack())
            assertSame(first, activity.host.getChildAt(0))
            assertTrue(first.translationX < 0f)
            assertEquals(1f, first.alpha, 0f)
            assertEquals(1f, second.alpha, 0f)
            assertEquals(0f, second.translationX, 0f)
            assertEquals(1, activity.models.getValue(NavigationHostTestActivity.DETAILS).clearCount)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(1f, first.alpha, 0f)
            assertEquals(0f, first.translationX, 0f)
        }
    }

    @Test
    fun `reduced motion still navigates and clears the removed model immediately`() = withMotionScale(0f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            assertEquals(1f, activity.host.getChildAt(0).alpha, 0f)
            assertEquals(0f, activity.host.getChildAt(0).translationX, 0f)
            assertTrue(activity.host.popBackStack())
            assertEquals(1f, activity.host.getChildAt(0).alpha, 0f)
            assertEquals(0f, activity.host.getChildAt(0).translationX, 0f)
            assertEquals(1, activity.models.getValue(NavigationHostTestActivity.DETAILS).clearCount)
        }
    }

    @Test
    fun `RTL reverses route travel and pausing settles the current editor`() = withRtlMotionScale(1f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            activity.host.layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL
            idleMain()
            assertEquals(android.view.View.LAYOUT_DIRECTION_RTL, activity.host.layoutDirection)
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            val editor = activity.host.getChildAt(0)
            assertTrue(editor.translationX < 0f)
            assertEquals(1f, editor.alpha, 0f)
            controller.pause()
            assertEquals(1f, editor.alpha, 0f)
            assertEquals(0f, editor.translationX, 0f)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(1f, editor.alpha, 0f)
            assertEquals(0f, editor.translationX, 0f)
        }
    }

    @Test
    fun `saving and detaching settle motion without losing draft or replaying a retired frame`() = withMotionScale(1f) {
        Robolectric.buildActivity(NavigationHostTestActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            activity.host.navigate(NavigationHostTestActivity.DETAILS)
            activity.editors.getValue(NavigationHostTestActivity.DETAILS).setText("motion draft")
            val editor = activity.host.getChildAt(0)
            activity.host.saveState()
            assertEquals(1f, editor.alpha, 0f)
            assertEquals(0f, editor.translationX, 0f)
            activity.host.popBackStack()
            val restored = activity.host.getChildAt(0)
            (activity.host.parent as android.view.ViewGroup).removeView(activity.host)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(1f, restored.alpha, 0f)
            assertEquals(0f, restored.translationX, 0f)
            assertEquals("motion draft", activity.models.getValue(NavigationHostTestActivity.DETAILS).draft)
        }
    }

    // Config.NONE omits the production manifests' supportsRtl application flag. Supply the
    // same platform capability before constructing Views, and restore process metadata after use.
    private fun withRtlMotionScale(scale: Float, block: () -> Unit) {
        val info = RuntimeEnvironment.getApplication().applicationInfo
        val flags = info.flags
        val targetSdk = info.targetSdkVersion
        info.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        info.targetSdkVersion = 28
        try { withMotionScale(scale, block) } finally {
            info.flags = flags
            info.targetSdkVersion = targetSdk
        }
    }

    // JVM fixture only. Restore the process setting even if an assertion fails.
    private fun withMotionScale(scale: Float, block: () -> Unit) {
        val type = android.animation.ValueAnimator::class.java
        val original = type.getDeclaredMethod("getDurationScale").invoke(null) as Float
        val setter = type.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        setter.invoke(null, scale)
        try { block() } finally { setter.invoke(null, original) }
    }

    private fun idleMain() { shadowOf(Looper.getMainLooper()).idle() }
}
