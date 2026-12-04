package app.smallthings.email.feature.mcp.ui

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowDialog
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeSettingsRow
import org.smallthingz.ui.SettingsToggleRow

@Config(sdk = [28], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class McpConsentBackActivityTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun loadingUnavailableAndRetryLeadToTheEmptyConnectedAppsList() {
        val entered = CompletableDeferred<Unit>()
        val releaseFailure = CompletableDeferred<Unit>()
        val empty = McpUiSnapshot()
        val facade = object : McpUiController by mock<McpUiController>() {
            override val snapshots = MutableStateFlow(McpUiSnapshot(available = false))
            override suspend fun refresh() {
                if (entered.complete(Unit)) releaseFailure.await() else snapshots.value = empty
            }
        }
        loadKoinModules(module {
            single<McpUiController> { facade }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
        })
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(false)
            Robolectric.buildActivity(McpSettingsActivity::class.java).use { settings ->
                settings.setup().visible().windowFocusChanged(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                ShadowChoreographer.setPaused(true)
                val host = settings.get()
                val root = host.window.decorView as ViewGroup
                fun notice(res: Int) = root.descendants.filterIsInstance<TextView>().any {
                    it.isShown && it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE &&
                        it.text.toString() == host.getString(res)
                }
                fun retry() = root.descendants.filterIsInstance<smallthingz.ui.components.NativeMaterialButtonView>()
                    .singleOrNull { it.isShown && it.label.getText().toString() == host.getString(R.string.mcp_reload) }
                awaitUi { entered.isCompleted && notice(R.string.mcp_loading) }
                assertNull(retry())
                captureConnectedApps("loading", host.findViewById(android.R.id.content))
                releaseFailure.complete(Unit)
                awaitUi { notice(R.string.mcp_unavailable) && retry()?.isEnabled == true }
                captureConnectedApps("unavailable", host.findViewById(android.R.id.content))
                assertTrue(checkNotNull(retry()).performClick())
                awaitUi { root.descendants.filterIsInstance<NativeSettingsRow>()
                    .any { it.isShown && it.titleView.text.toString() == host.getString(R.string.mcp_no_connections) } }
                assertNull(retry())
                assertFalse(notice(R.string.mcp_unavailable))
                captureConnectedApps("empty-after-retry", host.findViewById(android.R.id.content))
                assertEquals(empty, facade.snapshots.value)
            }
        } finally {
            releaseFailure.complete(Unit)
            ShadowChoreographer.setFrameDelay(delay)
            ShadowChoreographer.setPaused(paused)
        }
    }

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
                assertEquals(1, root.descendants.filterIsInstance<SettingsToggleRow>().count { it.isShown })
            }
        } finally {
            issued.cancel()
            ShadowChoreographer.setFrameDelay(frameDelay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    @Test
    fun originalAndStaleTicketsOpenFromTheBottomWithoutGranting() = exerciseBottom(dark = false)

    @Test
    fun darkLargeBottomConsentRemainsKeyboardReachable() {
        val originalScale = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(2f)
            exerciseBottom(dark = true)
        } finally {
            RuntimeEnvironment.setFontScale(originalScale)
        }
    }

    private fun exerciseBottom(dark: Boolean) {
        val request = McpUiBrokerConsent("synthetic", McpUiBroker("Example", "example.test.broker"), Long.MAX_VALUE)
        val facade = object : McpUiController by mock<McpUiController>() {
            override suspend fun brokerConsent(nonce: String) = when (nonce) {
                "unavailable" -> error("Synthetic read failure")
                "expired" -> request.copy(nonce = nonce, expiresAtMillis = 0L)
                else -> request.takeIf { it.nonce == nonce }
            }
            override suspend fun approveBroker(nonce: String): McpUiOutcome = error("Unexpected approval")
        }
        loadKoinModules(module {
            single<McpUiController> { facade }
            single<PushController> { mock() }
            single<ThemeManager> { mock {
                on { appThemeResourceId } doReturn (if (dark) R.style.Theme_Email_Dark else R.style.Theme_Email_Light)
                on { translucentDialogThemeResourceId } doReturn (if (dark) R.style.Theme_Email_Dark_Dialog_Translucent else R.style.Theme_Email_Light_Dialog_Translucent)
            } }
        })
        for (handle in listOf(request.nonce, "withdrawn", "expired", "unavailable")) {
            val intent = Intent(RuntimeEnvironment.getApplication(), McpConsentActivity::class.java)
                .putExtra(McpConsentActivity.EXTRA_BROKER_NONCE, handle)
            Robolectric.buildActivity(McpConsentActivity::class.java, intent).use { host ->
                host.setup().visible().windowFocusChanged(true)
                awaitUi { ShadowDialog.getLatestDialog()?.isShowing == true }
                val window = checkNotNull(ShadowDialog.getLatestDialog().window)
                assertEquals(Gravity.BOTTOM, window.attributes.gravity and Gravity.VERTICAL_GRAVITY_MASK)
                assertTrue(window.attributes.y >= 0)
                assertEquals("NativePermissionEnterFromBottom",
                    host.get().resources.getResourceEntryName(window.attributes.windowAnimations))
                val decor = window.decorView as ViewGroup
                if (dark) assertEquals(2f, decor.resources.configuration.fontScale, .01f)
                val action = decor.descendants.first { it.isShown && it.isEnabled && it.isClickable && it.isFocusable }
                assertTrue(action.requestFocusFromTouch() && action.isFocused)
                captureConnectedApps("consent-" + (if (dark) "dark-large-" else "light-") + handle, decor)
            }
        }
    }

    @Test
    fun readFailureIsDistinctFromMissingAndClosingCannotApprove() {
        val broken = object : McpUiController by mock<McpUiController>() {
            override suspend fun brokerConsent(nonce: String): McpUiBrokerConsent? = error("Synthetic store unavailable")
        }
        val model = McpBrokerConsentViewModel(broken, "synthetic")
        awaitUi { !model.state.value.loading }
        assertEquals(R.string.mcp_unavailable, model.state.value.notice)
        model.dismiss()
        awaitUi { model.state.value.finished }
        assertFalse(model.state.value.granted)
    }

    @Test
    fun failedExplicitDenialCanRetryTheSameRequest() {
        val request = McpUiBrokerConsent("synthetic", McpUiBroker("Example", "example.test.broker"), Long.MAX_VALUE)
        var calls = 0
        val facade = object : McpUiController by mock<McpUiController>() {
            override suspend fun brokerConsent(nonce: String) = request.takeIf { it.nonce == nonce }
            override suspend fun denyBroker(nonce: String): McpUiOutcome {
                check(nonce == request.nonce)
                return if (++calls == 1) McpUiOutcome.UNAVAILABLE else McpUiOutcome.APPLIED
            }
        }
        val model = McpBrokerConsentViewModel(facade, request.nonce)
        awaitUi { !model.state.value.loading }
        model.deny()
        awaitUi { model.state.value.notice == R.string.mcp_unavailable }
        assertFalse(model.state.value.finished)
        model.deny()
        awaitUi { model.state.value.finished }
        assertFalse(model.state.value.granted)
        assertEquals(2, calls)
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
