package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.os.Looper
import android.view.View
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
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
            val activity = controller.get()
            val decor = activity.window.decorView
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(Duration.ofMillis(32))
            activity.supportFragmentManager.executePendingTransactions()
            val toolbar = activity.findViewById<NativeMailToolbar>(R.id.toolbar)
            assertTrue(toolbar.menu.findItem(R.id.search).expandActionView())
            assertNotNull(activity.supportFragmentManager.findFragmentByTag("settings_search"))
            val width = decor.width
            val height = decor.height
            assertTrue(width > 0 && height > 0)

            // Keep frame callbacks separate from the immediate main-thread work. The result
            // fragment is committed now, before the newly scrolled holder can be created.
            ShadowChoreographer.setPaused(true)
            val key = "notification_actions_settings"
            activity.openSettingsSearchResult(key, "interaction_preferences")
            activity.supportFragmentManager.executePendingTransactions()
            val target = activity.supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as GeneralSettingsFragment
            val list = target.listView
            val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            assertTrue(position >= 0)
            assertNull("The selected row must start offscreen", list.findViewHolderForAdapterPosition(position))
            looper.idle()
            assertNull("The layout must still be pending after immediate tasks", list.findViewHolderForAdapterPosition(position))

            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, width, height)
            val holder = checkNotNull(list.findViewHolderForAdapterPosition(position))
            val action = (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeSettingsRow>().single()
            assertTrue("The exact offscreen preference must receive the reveal highlight", action.isSelected)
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
