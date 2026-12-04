package app.smallthings.email.legacy.ui.settings.general

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.BackEventCompat
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTopBarAction

@Config(sdk = [35], application = ReaderTestApp::class, qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class GeneralSettingsSearchBackTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun cancelledSearchKeepsQueryAndFreshBackRestoresInteractions() = checkBack(rtl = false)
    @Test @Config(qualifiers = "ar-rEG-ldrtl-w360dp-h640dp")
    fun cancelledRtlSearchKeepsQueryAndFreshBackRestoresInteractions() = checkBack(rtl = true)
    @Test fun searchBackCompletesWithSystemAnimationsDisabled() = checkBack(rtl = false, reducedMotion = true)

    private fun checkBack(rtl: Boolean, reducedMotion: Boolean = false) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val previousPause = ShadowChoreographer.isPaused()
        val previousFrame = ShadowChoreographer.getFrameDelay()
        val previousScale = ValueAnimator.getDurationScale()
        val scaleSetter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val controller = Robolectric.buildActivity(GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(context, "interaction_preferences"))
        try {
            if (reducedMotion) scaleSetter.invoke(null, 0f)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(true)
            controller.setup().visible()
            val activity = controller.get()
            repeat(80) { if (!activity.window.decorView.isAttachedToWindow) advancePausedFrames(16) }
            assertTrue("Interactions window must attach before gaining focus", activity.window.decorView.isAttachedToWindow)
            controller.windowFocusChanged(true)
            val manager = activity.supportFragmentManager
            val dispatcher = activity.onBackPressedDispatcher
            val container = activity.findViewById<ViewGroup>(R.id.generalSettingsContainer)
            val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
            fun View.visible() = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && getGlobalVisibleRect(Rect())
            fun state(): String = manager.fragments.joinToString { f ->
                val v = f.view
                "${f.javaClass.simpleName}=${f.lifecycle.currentState} ${v?.width}x${v?.height} " +
                    "visible=${v?.visible()} alpha=${v?.alpha} x=${v?.translationX} parent=${v?.parent === container}"
            } + " toolbar=${toolbar.width}x${toolbar.height} window=${toolbar.windowVisibility} focus=${activity.currentFocus}" +
                " stack=${manager.backStackEntryCount} query=${activity.settingsSearchQuery}" +
                " visibleNativeActions=" + toolbar.descendants.filterIsInstance<NativeTopBarAction>().count { it.visible() }
            fun await(description: String, condition: () -> Boolean) {
                repeat(80) {
                    if (condition()) return
                    advancePausedFrames(16)
                }
                fail("$description: ${state()}")
            }
            fun searchAction() = toolbar.descendants.filterIsInstance<NativeTopBarAction>()
                .map { it.accessibilityAction }
                .singleOrNull { action ->
                    action.visible() && action.isEnabled &&
                        action.createAccessibilityNodeInfo()?.contentDescription == activity.getString(R.string.search_action)
                }
            await("Interactions and Search must be visible before opening") {
                val shown = manager.findFragmentById(container.id) as? GeneralSettingsFragment
                shown?.isResumed == true && shown.listView.visible() && searchAction() != null
            }
            val source = manager.findFragmentById(container.id) as GeneralSettingsFragment
            fun bounds(view: View) = Rect().also { assertTrue(view.getGlobalVisibleRect(it)) }
            val sourceBounds = bounds(source.requireView())
            assertEquals(0, manager.backStackEntryCount)
            assertTrue(searchAction()!!.performClick())
            val search = manager.findFragmentById(container.id) as SettingsSearchFragment
            val body = search.requireView() as ViewGroup
            val keyboard = shadowOf(requireNotNull(activity.getSystemService(InputMethodManager::class.java)))
            fun settled() = search.isResumed && body.visible() && body.parent === container &&
                body.alpha == 1f && body.translationX == 0f
            fun editor() = toolbar.descendants.filterIsInstance<EditText>().singleOrNull { it.visible() }
            await("Search must settle with the editor focused and keyboard visible") {
                settled() && editor()?.hasFocus() == true && keyboard.isSoftInputVisible
            }
            val field = requireNotNull(editor())
            val query = activity.getString(R.string.settings_theme_label)
            field.setText(query)
            field.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            fun firstResult() = body.descendants.filterIsInstance<NativeSettingsRow>().firstOrNull { it.visible() }
            await("Submitting must hide the IME and keep a visible result") {
                !keyboard.isSoftInputVisible && field.isFocused && firstResult() != null
            }
            val result = requireNotNull(firstResult())
            val initialItem = toolbar.menu.findItem(R.id.search)
            val searchBounds = bounds(body)
            assertEquals(!reducedMotion, ValueAnimator.areAnimatorsEnabled())
            assertEquals(rtl, body.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            assertEquals(1, manager.backStackEntryCount)
            assertFalse("The expanded toolbar must yield Back to the IME and FragmentManager",
                toolbar.isBackInvokedCallbackEnabled)

            var commits = 0
            var cancels = 0
            val progress = mutableListOf<Float>()
            manager.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
                override fun onBackStackChanged() = Unit
                override fun onBackStackChangeProgressed(backEvent: BackEventCompat) { progress += backEvent.progress }
                override fun onBackStackChangeCancelled() { cancels++ }
                override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
                    if (fragment === search && pop) {
                        commits++
                    }
                }
            })
            fun event(p: Float) = BackEventCompat(if (rtl) container.width.toFloat() else 0f, 20f, p,
                if (rtl) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT)
            fun seek() {
                val before = progress.size
                dispatcher.dispatchOnBackStarted(event(0f))
                advancePausedFrames(32)
                dispatcher.dispatchOnBackProgressed(event(.25f))
                advancePausedFrames(16)
                val first = body.translationX
                dispatcher.dispatchOnBackProgressed(event(.65f))
                advancePausedFrames(16)
                assertEquals(listOf(.25f, .65f), progress.drop(before))
                val currentItem = toolbar.menu.findItem(R.id.search)
                if (reducedMotion) {
                    assertEquals(state(), 0f, first, 0f)
                    assertEquals(state(), 0f, body.translationX, 0f)
                    assertEquals(state(), 1f, body.alpha, 0f)
                } else {
                    assertTrue(state(), if (rtl) first < 0f else first > 0f)
                    assertTrue(state(), abs(body.translationX) > abs(first) && body.alpha > 0f && body.alpha < 1f)
                }
                assertSame(initialItem, currentItem)
                assertTrue(currentItem.isActionViewExpanded)
                assertEquals(query, activity.settingsSearchQuery)
            }
            seek()
            val releaseX = abs(body.translationX)
            val releaseAlpha = body.alpha
            dispatcher.dispatchOnBackCancelled()
            var animatedReturn = false
            await("Cancelled search must settle") {
                val distance = abs(body.translationX)
                if (distance > 0f && distance < releaseX && body.alpha > releaseAlpha && body.alpha < 1f) {
                    animatedReturn = true
                }
                settled() && cancels == 1
            }
            if (!reducedMotion) assertTrue("Cancel must animate the released Search surface back to rest", animatedReturn)
            assertEquals(searchBounds, bounds(body))
            assertEquals(0, commits)
            assertSame(search, manager.findFragmentById(container.id))
            assertSame(result, firstResult())
            assertSame(field, editor())
            assertTrue("The same mounted editor must retain its existing focus across cancellation", field.isFocused && field.hasFocus())
            assertEquals(query, field.text.toString())
            assertFalse(keyboard.isSoftInputVisible)
            assertEquals(1, manager.backStackEntryCount)
            seek()
            dispatcher.onBackPressed()
            if (!rtl && !reducedMotion) {
                await("Reopened search must be available through the visible native button") {
                    manager.backStackEntryCount == 0 && !toolbar.menu.findItem(R.id.search).isActionViewExpanded &&
                        searchAction() != null
                }
                assertEquals(1, commits)
                assertEquals("", activity.settingsSearchQuery)
                assertTrue(requireNotNull(searchAction()).performClick())
                val next = manager.findFragmentById(container.id) as SettingsSearchFragment
                assertNotSame(search, next)
                await("Fresh search must mount, focus and show the keyboard") {
                    next.isResumed && next.requireView().visible() && editor()?.isFocused == true && keyboard.isSoftInputVisible
                }
                assertEquals(1, manager.backStackEntryCount)
                val nextEditor = requireNotNull(editor())
                assertEquals("", nextEditor.text.toString())
                nextEditor.setText(query)
                nextEditor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
                assertEquals(query, activity.settingsSearchQuery)
                assertFalse(keyboard.isSoftInputVisible)
                dispatcher.onBackPressed()
            }
            await("A fresh completed Back must restore the same visible subsection and toolbar") {
                source.isResumed && source.listView.visible() && manager.backStackEntryCount == 0 &&
                    !toolbar.menu.findItem(R.id.search).isActionViewExpanded && searchAction() != null
            }
            assertEquals(0f, source.requireView().translationX, 0f)
            assertEquals(1f, source.requireView().alpha, 0f)
            assertEquals(sourceBounds, bounds(source.requireView()))
            assertSame(source, manager.findFragmentById(container.id))
            assertEquals(1, commits)
            assertEquals("", activity.settingsSearchQuery)
            assertFalse(keyboard.isSoftInputVisible)
            assertFalse(activity.isFinishing)
        } finally {
            try { controller.close() } finally {
                if (reducedMotion) scaleSetter.invoke(null, previousScale)
                ShadowChoreographer.setFrameDelay(previousFrame)
                ShadowChoreographer.setPaused(previousPause)
            }
        }
    }
}
