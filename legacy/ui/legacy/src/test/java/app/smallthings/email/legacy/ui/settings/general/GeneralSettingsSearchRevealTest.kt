package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.test.R as TestR
import java.time.Duration
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

@Config(sdk = [28], qualifiers = "w360dp-h320dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class GeneralSettingsSearchRevealTest : LegacyMailRobolectricTest() {
    @Test
    fun offscreenSearchResultIsHighlightedAfterItsFirstLayout() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn TestR.style.Theme_ComposerDraftTest_Light } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val previousPause = ShadowChoreographer.isPaused()
        val previousDelay = ShadowChoreographer.getFrameDelay()
        val controller = Robolectric.buildActivity(
            GeneralSettingsActivity::class.java,
            GeneralSettingsActivity.getIntent(context, "interaction_preferences"),
        )
        var primaryFailure: Throwable? = null
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            // Bootstrap the window, then let the bounded looper steps drive real frame work.
            ShadowChoreographer.setPaused(false)
            try {
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(true)
            }
            val activity = controller.get()
            val decor = activity.window.decorView
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofMillis(32))
            activity.supportFragmentManager.executePendingTransactions()
            val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
            assertTrue(toolbar.menu.findItem(R.id.search).expandActionView())
            assertNotNull(activity.supportFragmentManager.findFragmentByTag("settings_search"))
            assertTrue(decor.width > 0 && decor.height > 0)
            val key = "notification_actions_settings"
            activity.openSettingsSearchResult(key, "interaction_preferences")
            activity.supportFragmentManager.executePendingTransactions()
            val target = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
            val list = target.listView
            val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            assertTrue(position >= 0)
            assertNull("The selected row must start offscreen", list.findViewHolderForAdapterPosition(position))
            fun revealedRow(): NativeSettingsRow? {
                val holder = list.findViewHolderForAdapterPosition(position) ?: return null
                return (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>()
                    .singleOrNull { it.isShown && it.getGlobalVisibleRect(Rect()) }
            }

            // Let the actual window traverse and deliver normal UI work. Sample within the
            // brief search-result highlight without prescribing a handler/layout ordering.
            var action = revealedRow()
            repeat(25) {
                if (action?.isSelected != true) {
                    looper.idleFor(Duration.ofMillis(16))
                    action = revealedRow()
                }
            }
            val result = checkNotNull(action) { "The exact offscreen preference must become visible" }
            assertTrue("The exact offscreen preference must receive the reveal highlight", result.isSelected)
            assertTrue("The search destination must be visible", target.isVisible)
            assertTrue("The exact result must remain keyboard-focusable", result.isFocusable)
            if (!result.isInTouchMode || result.isFocusableInTouchMode) {
                assertTrue("The exact result must receive keyboard focus", result.isFocused)
            }
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                controller.close()
            } catch (cleanupFailure: Throwable) {
                val primary = primaryFailure ?: throw cleanupFailure
                if (primary !== cleanupFailure) primary.addSuppressed(cleanupFailure)
            } finally {
                ShadowChoreographer.setPaused(previousPause)
                ShadowChoreographer.setFrameDelay(previousDelay)
            }
        }
    }
}
