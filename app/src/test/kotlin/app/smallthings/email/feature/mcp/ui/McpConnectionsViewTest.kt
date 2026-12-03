package app.smallthings.email.feature.mcp.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.view.ParagraphView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class McpConnectionsViewTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun approvedAppAndItsSessionUseOneListAndOneEmptyState() = exercise {
        val grant = snapshots.value.brokers.single()
        val session = connection("session", "Assistant")
        update(session)
        val toggle = list.descendants.filterIsInstance<NativeToggleRow>().single { it.isShown }
        val row = rows(session.name).single()
        assertSame(toggle.parent, row.parent)
        assertTrue(row.isFocusable && row.hasAccessibilityClick())
        update()
        assertTrue(toggle.isShown)
        assertTrue(rows(host.getString(R.string.mcp_no_connections)).isEmpty())
        runBlocking { whenever(controller.revokeBroker(grant.id, grant.revision)).thenReturn(McpUiOutcome.APPLIED) }
        assertTrue(toggle.performClick())
        idle()
        runBlocking { verify(controller).revokeBroker(grant.id, grant.revision) }
        snapshots.value = snapshots.value.copy(brokers = emptyList())
        rebind()
        assertTrue(rows(host.getString(R.string.mcp_no_connections)).single().isShown)
        assertFalse(toggle.isAttachedToWindow)
    }

    @Test
    fun equalAppLabelsUseTheExactGrantAndLeaveUnpairedHistoryReachable() = exercise {
        val first = snapshots.value.brokers.single()
        val other = first.copy(id = "replacement", revision = 2)
        val old = connection("old", "Old client").copy(brokerGrantId = null, revoked = true)
        val firstSession = connection("first-session", "First client")
        val otherSession = connection("replacement-session", "Second client").copy(brokerGrantId = other.id)
        snapshots.value = snapshots.value.copy(brokers = listOf(first, other))
        update(old, otherSession, firstSession)
        val firstRow = rows(firstSession.name).single()
        val secondRow = rows(otherSession.name).single()
        val history = rows(old.name).single()
        val parent = firstRow.parent as android.view.ViewGroup
        val toggles = list.descendants.filterIsInstance<NativeToggleRow>().filter { it.isShown }.toList()
        assertEquals(2, toggles.size)
        assertEquals(parent.indexOfChild(toggles[0]) + 1, parent.indexOfChild(firstRow))
        assertEquals(parent.indexOfChild(toggles[1]) + 1, parent.indexOfChild(secondRow))
        assertTrue(parent.indexOfChild(history) > parent.indexOfChild(secondRow))
        assertTrue(history.detailView.isShown)
        assertEquals(old.broker.label, history.detailView.text.toString())
        assertTrue(firstRow.requestFocusFromTouch())
        activate(firstRow)
        assertEquals(firstSession.id, vm.state.value.form?.id)
        vm.home()
        activate(history)
        assertTrue(checkNotNull(vm.state.value.form).revoked)
        vm.home()
        snapshots.value = snapshots.value.copy(brokers = listOf(first, other.copy(revision = 3)))
        val calls = mockingDetails(controller).invocations.size
        toggles[1].performClick()
        idle()
        assertEquals(calls, mockingDetails(controller).invocations.size)
        rebind()
        assertSame(secondRow, rows(otherSession.name).single())
    }

    @Test
    fun largeTextInLightAndDarkKeepsSessionLabelsAndKeyboardActions() = exercise {
        val session = connection("current-session", "Accessible assistant")
        val otherApp = McpUiBroker("Calendar", "example.test.calendar")
        snapshots.value = snapshots.value.copy(brokers = snapshots.value.brokers +
            McpUiBrokerGrant("calendar", 1, otherApp))
        update(session, connection("calendar-session", "Schedule review").copy(broker = otherApp, brokerGrantId = "calendar"))
        val configuration = android.content.res.Configuration(host.resources.configuration).apply { fontScale = 2f }
        for ((theme, dark) in listOf(R.style.Theme_Email_Light to false, R.style.Theme_Email_Dark to true)) {
            val context = android.view.ContextThemeWrapper(host.createConfigurationContext(configuration), theme)
            val ui = context.reverbUiEnvironment()
            assertEquals(dark, ui.darkTheme)
            McpConnectionsView(context, ui, vm) { error("No pending consent") }.use { view ->
                mount(view)
                view.background = ui.appearance.backdrops.pageBackground(ui.colors)
                view.bind(snapshots.value, vm.state.value, ui)
                idle()
                captureConnectedApps(if (dark) "dark-large" else "light-large", view)
                val row = view.descendants.filterIsInstance<NativeSettingsRow>().single {
                    it.isShown && it.titleView.text.toString() == session.name
                }
                assertEquals(2f, row.resources.configuration.fontScale, 0.01f)
                assertTrue(row.width > 0 && row.titleView.height > 0)
                assertFalse(row.detailView.isShown)
                assertTrue(row.requestFocusFromTouch() && row.isFocused && row.hasAccessibilityClick())
                view.bind(snapshots.value, vm.state.value, ui)
                assertTrue(row.isFocused)
                assertTrue(session.name in row.accessibleLabel() && session.broker.label in row.accessibleLabel())
                for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
                    row.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_ENTER))
                }
                idle()
                assertEquals(session.id, vm.state.value.form?.id)
                vm.home()
            }
        }
    }

    @Test
    fun savedPairingShowsReviewAndRemoveWithoutAnotherApprovedToggle() = exercise {
        val app = McpUiBroker("Previously paired", "example.test.saved")
        val grant = McpUiBrokerGrant("paired", 7, app)
        val choice = McpUiAvailableBroker("hint", app, Long.MAX_VALUE)
        snapshots.value = snapshots.value.copy(savedPairings = listOf(McpUiSavedPairing(grant, choice)))
        rebind()
        assertEquals(1, list.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })
        val review = rows(app.label).single()
        assertTrue(host.getString(R.string.mcp_review_available_app) in review.accessibleLabel())
        activate(review)
        assertEquals(listOf(choice), selectedApps)
        runBlocking { whenever(controller.revokeBroker(grant.id, grant.revision)).thenReturn(McpUiOutcome.APPLIED) }
        activate(rows(host.getString(R.string.mcp_remove_pairing)).single())
        runBlocking { verify(controller).revokeBroker(grant.id, grant.revision) }
        snapshots.value = snapshots.value.copy(savedPairings = listOf(McpUiSavedPairing(grant, null)))
        rebind()
        assertTrue(host.getString(R.string.mcp_remove_pairing) in rows(app.label).single().accessibleLabel())
        assertTrue(rows(host.getString(R.string.mcp_remove_pairing)).isEmpty())
    }

    @Test
    fun availableAppHasASeparateReviewAndKeepsExistingConnectionRows() = exercise {
        val existing = connection("prior-1234ABCD", "Already connected")
        update(existing)
        val prior = rows(existing.name).single()
        val choice = McpUiAvailableBroker("hint", McpUiBroker("New app", "example.test.available"), Long.MAX_VALUE)
        snapshots.value = snapshots.value.copy(availableBrokers = listOf(choice))
        rebind()
        assertTrue(list.descendants.filterIsInstance<ParagraphView>().any {
            it.isShown && it.getText().toString() == host.getString(R.string.mcp_available_apps)
        })
        assertFalse(list.descendants.filterIsInstance<ParagraphView>().any {
            it.isShown && it.getText().toString() == host.getString(R.string.mcp_requests)
        })
        activate(rows(choice.broker.label).single())
        assertEquals(listOf(choice), selectedApps)
        assertSame(prior, rows(existing.name).single())
        snapshots.value = snapshots.value.copy(availableBrokers = emptyList())
        rebind()
        assertTrue(rows(choice.broker.label).isEmpty())
        assertSame(prior, rows(existing.name).single())
        assertEquals(1, list.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })
    }

    @Test
    fun equalNamesBehindOneBrokerOpenTheirOwnLatestConnectionAndKeepTheNativeRows() = exercise {
        val first = connection("first-A1234WXYZ", "Assistant")
        val second = connection("second-B1234WXYZ", "Assistant")
        update(first, second)
        val (firstRow, secondRow) = rows("Assistant")
        assertEquals(1, list.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })
        assertTrue(rows(host.getString(R.string.mcp_no_connections)).isEmpty())
        val firstRef = host.getString(R.string.mcp_connection_reference, "A1234WXYZ")
        val secondRef = host.getString(R.string.mcp_connection_reference, "B1234WXYZ")
        assertTrue(firstRow.detailView.isShown && secondRow.detailView.isShown)
        assertEquals(firstRef, firstRow.detailView.text.toString())
        assertEquals(secondRef, secondRow.detailView.text.toString())
        val firstLabel = firstRow.accessibleLabel()
        val secondLabel = secondRow.accessibleLabel()
        assertTrue(firstRef in firstLabel && secondRef in secondLabel)
        assertTrue(firstLabel != secondLabel)

        assertTrue(secondRow.requestFocusFromTouch())
        update(second, first)
        assertSame(secondRow, rows("Assistant")[0])
        assertSame(firstRow, rows("Assistant")[1])
        assertEquals(firstLabel, firstRow.accessibleLabel())
        assertEquals(secondLabel, secondRow.accessibleLabel())
        assertTrue(secondRow.isFocused)

        activate(secondRow)
        val form = checkNotNull(vm.state.value.form)
        assertEquals(second.id, form.id)
        McpConnectionFormView(host, environment, form, vm).use { detail ->
            detail.bind(form, snapshots.value, vm.state.value, environment)
            assertTrue(detail.descendants.filterIsInstance<ParagraphView>().any { secondRef in it.getText().toString() })
        }
        vm.home()
        val other = second.copy(id = "other-package", broker = second.broker.copy(packageName = "example.test.other"))
        update(second, first, other)
        val packageLabel = host.getString(R.string.mcp_connection_broker_package, second.broker.label, "example.test.other")
        assertEquals(packageLabel, rows("Assistant").last().detailView.text.toString())
        assertEquals("Assistant, $packageLabel", rows("Assistant").last().accessibleLabel())

        val renamed = second.copy(name = "Renamed assistant", revision = 2)
        update(first, renamed, bind = false)
        activate(secondRow)
        assertEquals(renamed.id, vm.state.value.form?.id)
        assertEquals(renamed.name, vm.state.value.form?.name)
        assertEquals(renamed.revision, vm.state.value.form?.revision)
        vm.home()
        rebind()
        assertSame(secondRow, rows(renamed.name).single())
        assertEquals("Renamed assistant, Test broker", secondRow.accessibleLabel())
        assertEquals("Assistant, Test broker", firstRow.accessibleLabel())

        activate(firstRow)
        assertEquals(first.id, vm.state.value.form?.id)
    }

    @Test
    fun disconnectRefreshShowsTheCurrentStateAndEmptyListDoesNotRemoveTheBroker() = exercise {
        val none = host.getString(R.string.mcp_no_connections)
        assertTrue(rows(none).isEmpty())
        assertEquals(1, list.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })

        val active = connection("active-1234AAAA", "Assistant")
        val disabled = connection("disabled-1234BBBB", "Assistant").copy(enabled = false)
        val disconnected = host.getString(R.string.mcp_disconnected)
        val activeRef = host.getString(R.string.mcp_connection_reference, "1234AAAA")
        val disabledRef = host.getString(R.string.mcp_connection_reference, "1234BBBB")
        update(active, disabled)
        val (activeRow, disabledRow) = rows(active.name)
        assertTrue(activeRow.isClickable && activeRow.isFocusable && activeRow.hasAccessibilityClick())
        assertTrue(rows(none).isEmpty())
        assertTrue(activeRef in activeRow.accessibleLabel())
        assertTrue(disconnected !in activeRow.accessibleLabel())
        assertTrue(disabledRef in disabledRow.accessibleLabel() && disconnected in disabledRow.accessibleLabel())

        val revoked = active.copy(enabled = false, revoked = true, revision = 2)
        runBlocking {
            whenever(controller.revokeConnection(active.id, active.revision)).thenAnswer {
                update(revoked, disabled, bind = false)
                McpUiOutcome.APPLIED
            }
        }
        activate(activeRow)
        val form = checkNotNull(vm.state.value.form)
        assertEquals(active.id, form.id)
        McpConnectionFormView(host, environment, form, vm).use { detail ->
            detail.bind(form, snapshots.value, vm.state.value, environment)
            assertTrue(detail.descendants.filterIsInstance<ParagraphView>().any { activeRef in it.getText().toString() })
            mount(detail)
            val button = detail.descendants.filterIsInstance<NativeMaterialButtonView>().single {
                it.label.getText().toString() == host.getString(R.string.mcp_revoke) && it.isShown
            }
            assertTrue(button.performClick())
            idle()
        }
        runBlocking { verify(controller).revokeConnection(active.id, active.revision) }
        assertNull(vm.state.value.form)

        mount(list)
        rebind()
        val disconnectedRows = rows(active.name)
        assertEquals(2, disconnectedRows.size)
        assertTrue(disconnectedRows.all { disconnected in it.accessibleLabel() })
        assertEquals(2, disconnectedRows.map { it.accessibleLabel() }.distinct().size)
        val disconnectedRow = disconnectedRows.single { activeRef in it.accessibleLabel() }
        assertSame(activeRow, disconnectedRow)
        activate(disconnectedRow)
        assertEquals(active.id, vm.state.value.form?.id)
        assertTrue(checkNotNull(vm.state.value.form).revoked)
        assertEquals(revoked.revision, vm.state.value.form?.revision)

        vm.home()
        update(bind = false)
        disconnectedRow.performClick()
        assertNull(vm.state.value.form)
        rebind()
        assertFalse(disconnectedRow.isAttachedToWindow)
        assertFalse(disconnectedRow.isClickable)
        assertFalse(disconnectedRow.isFocusable)
        assertFalse(disconnectedRow.hasAccessibilityClick())
        assertNull(disconnectedRow.contentDescription)
        val settledView = vm.state.value
        val settledSnapshot = snapshots.value
        val controllerCalls = mockingDetails(controller).invocations.size
        // The platform can report listener dispatch after the row's bound action has been cleared.
        disconnectedRow.performClick()
        disconnectedRow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        idle()
        assertEquals(settledView, vm.state.value)
        assertEquals(settledSnapshot, snapshots.value)
        assertEquals(controllerCalls, mockingDetails(controller).invocations.size)
        assertTrue(rows(none).isEmpty())
        assertEquals(1, list.descendants.filterIsInstance<NativeToggleRow>().count { it.isShown })
    }

    private fun NativeSettingsRow.hasAccessibilityClick(): Boolean =
        createAccessibilityNodeInfo()?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true

    private fun NativeSettingsRow.accessibleLabel() =
        checkNotNull(createAccessibilityNodeInfo()?.contentDescription).toString()

    private fun exercise(test: Fixture.() -> Unit) {
        val paused = ShadowChoreographer.isPaused()
        val frameDelay = ShadowChoreographer.getFrameDelay()
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).use { activity ->
                activity.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar)
                ShadowChoreographer.setPaused(false)
                activity.setup().visible().windowFocusChanged(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                ShadowChoreographer.setPaused(true)
                Fixture(activity.get()).use(test)
            }
        } finally {
            ShadowChoreographer.setFrameDelay(frameDelay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    private class Fixture(val host: ComponentActivity) : AutoCloseable {
        private val broker = McpUiBroker("Test broker", "example.test.broker")
        val snapshots = MutableStateFlow(McpUiSnapshot(brokers = listOf(McpUiBrokerGrant("grant", 1, broker))))
        val controller = mock<McpUiController> { on { snapshots } doReturn this@Fixture.snapshots }
        val environment = host.reverbUiEnvironment()
        val vm = ViewModelProvider(host, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                McpUiViewModel(controller, Dispatchers.Main.immediate) as T
        })[McpUiViewModel::class.java]
        val selectedApps = mutableListOf<McpUiAvailableBroker>()
        val list = McpConnectionsView(host, environment, vm, { selectedApps += it }) { error("No broker requests in this fixture") }

        init {
            mount(list)
            rebind()
            assertFalse(vm.state.value.loading)
        }

        fun connection(id: String, name: String) =
            McpUiConnection(id, 1, name, broker, McpUiPolicy(emptySet(), emptyMap()), enabled = true, brokerGrantId = "grant")

        fun update(vararg connections: McpUiConnection, bind: Boolean = true) {
            snapshots.value = snapshots.value.copy(connections = connections.toList())
            if (bind) rebind()
        }

        fun rebind() {
            list.bind(snapshots.value, vm.state.value, environment)
            idle()
        }

        fun mount(view: View) {
            host.setContentView(view)
            idle()
            assertTrue(view.isAttachedToWindow && view.hasWindowFocus())
        }

        fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

        fun rows(name: String): List<NativeSettingsRow> =
            list.descendants.filterIsInstance<NativeSettingsRow>().filter {
                it.isShown && it.titleView.text.toString() == name
            }.toList()

        fun activate(row: NativeSettingsRow) {
            assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            idle()
        }

        override fun close() = list.close()
    }
}
