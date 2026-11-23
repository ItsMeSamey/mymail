package app.smallthings.email.core.ui.navigation

import android.content.Intent
import android.os.Looper
import androidx.lifecycle.Lifecycle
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

    private fun idleMain() { shadowOf(Looper.getMainLooper()).idle() }
}
