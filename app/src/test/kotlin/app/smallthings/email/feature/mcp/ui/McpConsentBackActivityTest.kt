package app.smallthings.email.feature.mcp.ui

import android.app.Activity
import android.os.Looper
import android.view.ViewGroup
import androidx.core.view.descendants
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.controller.push.PushController
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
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
import smallthingz.ui.components.NativeToggleRow

@Config(sdk = [28], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class McpConsentBackActivityTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun backDuringReviewReturnsToSettingsWithoutConnectingTheSavedApp() {
        val broker = McpUiBroker("Saved runner", "example.test.saved")
        val saved = McpUiBrokerGrant("saved", 5, broker)
        val existing = McpUiBrokerGrant("already", 8, McpUiBroker("Other client", "example.test.other"))
        val choice = McpUiAvailableBroker("local-choice", broker, Long.MAX_VALUE)
        val issued = CompletableDeferred<McpUiBrokerConsent>()
        val reviewed = CompletableDeferred<String>()
        val dismissed = CompletableDeferred<String>()
        val accepted = CompletableDeferred<String>()
        val facade = object : McpUiController by mock<McpUiController>() {
            override val snapshots = MutableStateFlow(McpUiSnapshot(brokers = listOf(existing),
                savedPairings = listOf(McpUiSavedPairing(saved, choice))))
            override suspend fun refresh() = Unit
            override suspend fun beginBrokerReview(selector: String): McpUiBrokerConsent {
                reviewed.complete(selector)
                return issued.await()
            }
            override suspend fun denyBroker(nonce: String): McpUiOutcome {
                snapshots.value = snapshots.value.copy(savedPairings = listOf(McpUiSavedPairing(saved, null)))
                dismissed.complete(nonce)
                return McpUiOutcome.APPLIED
            }
            override suspend fun approveBroker(nonce: String): McpUiOutcome {
                accepted.complete(nonce)
                return McpUiOutcome.APPLIED
            }
        }
        loadKoinModules(module {
            single<McpUiController> { facade }
            single<PushController> { mock() }
            single<ThemeManager> { mock {
                on { appThemeResourceId } doReturn R.style.Theme_Email_Light
                on { translucentDialogThemeResourceId } doReturn R.style.Theme_Email_Light_Dialog_Translucent
            } }
        })
        val paused = ShadowChoreographer.isPaused()
        val frameDelay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(false)
            Robolectric.buildActivity(McpSettingsActivity::class.java).use { settings ->
                settings.setup().visible().windowFocusChanged(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                ShadowChoreographer.setPaused(true)
                val host = settings.get()
                val root = host.window.decorView as ViewGroup
                fun savedRow() = root.descendants.filterIsInstance<NativeSettingsRow>()
                    .singleOrNull { it.isShown && it.titleView.text.toString() == broker.label }
                awaitUi { savedRow()?.isEnabled == true }
                assertTrue(checkNotNull(savedRow()).performClick())
                val intent = checkNotNull(shadowOf(host).nextStartedActivity)
                assertEquals(McpConsentActivity::class.java.name, intent.component?.className)
                assertEquals(choice.selector, intent.getStringExtra(McpConsentActivity.EXTRA_AVAILABLE_BROKER))
                settings.windowFocusChanged(false).pause()
                ShadowChoreographer.setPaused(false)
                Robolectric.buildActivity(McpConsentActivity::class.java, intent).use { review ->
                    review.setup().visible().windowFocusChanged(true)
                    ShadowChoreographer.setPaused(true)
                    awaitUi { reviewed.isCompleted }
                    review.get().onBackPressedDispatcher.onBackPressed()
                    assertFalse(accepted.isCompleted)
                    issued.complete(McpUiBrokerConsent("issued-on-review", broker, Long.MAX_VALUE))
                    awaitUi { review.get().isFinishing && dismissed.isCompleted }
                    assertEquals("issued-on-review", runBlocking { dismissed.await() })
                    assertEquals(Activity.RESULT_CANCELED, shadowOf(review.get()).resultCode)
                }
                settings.resume().visible().windowFocusChanged(true)
                awaitUi {
                    val description = savedRow()?.createAccessibilityNodeInfo()?.contentDescription?.toString()
                    description?.contains(host.getString(R.string.mcp_remove_pairing)) == true
                }
                assertFalse(accepted.isCompleted)
                assertEquals(listOf(existing), facade.snapshots.value.brokers)
                assertEquals(1, root.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })
            }
        } finally {
            issued.cancel()
            ShadowChoreographer.setFrameDelay(frameDelay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    private fun awaitUi(condition: () -> Boolean) {
        val until = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        val main = shadowOf(Looper.getMainLooper())
        while (!condition() && System.nanoTime() < until) {
            main.idleFor(Duration.ofMillis(16))
            Thread.sleep(5)
        }
        assertTrue("Expected Android window and controller state", condition())
    }
}
