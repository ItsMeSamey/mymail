package app.smallthings.email.legacy.ui.messagelist

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ActionMode
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.WireReopenApplication
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.legacy.ui.messagelist.NativeMailActionModeTest.Host
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowPausedLooper

class MessageListPullToRefreshTest : RobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h780dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun emptyMailboxAcceptsAPullStartingOnItsVisibleHint() {
        val host = Robolectric.buildActivity(Activity::class.java)
        val activity = host.get()
        activity.setTheme(R.style.Theme_Email_Light)
        try {
            host.setup().visible()
            activity.setContentView(R.layout.message_list_fragment)
            val root = activity.findViewById<View>(R.id.message_list_coordinator)
            val surface = root.findViewById<SwipeRefreshLayout>(R.id.swiperefresh)
            val list = root.findViewById<RecyclerView>(R.id.message_list)
            list.layoutManager = LinearLayoutManager(activity)
            list.adapter = androidx.recyclerview.widget.ConcatAdapter()
            root.findViewById<View>(R.id.message_list_empty).visibility = View.VISIBLE
            val hint = root.findViewById<TextView>(R.id.message_list_empty_hint)
            hint.setText(R.string.message_list_not_synced_hint)
            surface.bindMessageListRefresh(list, "Sync account") {}
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 360, 640)

            val hintOrigin = IntArray(2).also(hint::getLocationInWindow)
            val rootOrigin = IntArray(2).also(root::getLocationInWindow)
            val x = (hintOrigin[0] - rootOrigin[0] + hint.width / 2).toFloat()
            val y = (hintOrigin[1] - rootOrigin[1] + hint.height / 2).toFloat()
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int, offset: Int, elapsed: Long) {
                val event = MotionEvent.obtain(start, start + elapsed, action, x, y + offset, 0)
                try { root.dispatchTouchEvent(event) } finally { event.recycle() }
            }

            assertThat(hint.isShown).isTrue()
            assertThat(list.canScrollVertically(-1)).isFalse()
            assertThat(surface.isRefreshing).isFalse()
            dispatch(MotionEvent.ACTION_DOWN, 0, 0)
            for (step in 1..8) dispatch(MotionEvent.ACTION_MOVE, step * 30, step * 16L)
            dispatch(MotionEvent.ACTION_UP, 240, 150)
            assertThat(surface.isRefreshing).isTrue()
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun accessibilityRefreshFollowsAvailabilityAndAllowsOneRequestAtATime() {
        val context: Context = RuntimeEnvironment.getApplication()
        val surface = SwipeRefreshLayout(context)
        val list = RecyclerView(context)
        surface.addView(FrameLayout(context).apply { addView(list) })
        var calls = 0
        surface.bindMessageListRefresh(list, "Sync account") { calls++ }
        val actionId = R.id.message_list_pull_to_refresh

        surface.isEnabled = false
        assertThat(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId }).isFalse()
        assertThat(surface.performAccessibilityAction(actionId, null)).isFalse()
        surface.isEnabled = true
        assertThat(surface.createAccessibilityNodeInfo().actionList.any { it.id == actionId && it.label == "Sync account" }).isTrue()
        assertThat(surface.performAccessibilityAction(actionId, null)).isTrue()
        assertThat(surface.isRefreshing).isTrue()
        assertThat(surface.performAccessibilityAction(actionId, null)).isFalse()
        assertThat(calls).isEqualTo(1)

        surface.isRefreshing = false
        assertThat(surface.performAccessibilityAction(actionId, null)).isTrue()
        assertThat(calls).isEqualTo(2)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class MessageListSelectionRecreationTest {
    @Test
    fun restoredMailboxKeepsTheSameSelectedMessage() = restoreMailbox(afterEpoch = 41L)

    @Test
    fun restoredMailboxRequiresReselectionAfterUidValidityChanges() = restoreMailbox(afterEpoch = 42L)

    private fun restoreMailbox(afterEpoch: Long) {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val initial = koin.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = "fixture@example.invalid", identities = listOf(Identity(email = "fixture@example.invalid")),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        val folder = runBlocking {
            manager.create(initial)
            val store = koin.get<MessageStoreManager>().getMessageStore(initial.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            store.setFolderExtraNumber(id, "imapUidValidity", 41L)
            val local = koin.get<BackendStorageFactory>().createBackendStorage(initial.id).getFolder("INBOX")
            val message = "From: sender@example.invalid\r\nSubject: Selected\r\nMessage-ID: <selected@example.invalid>\r\n\r\nBody"
            local.saveMessage(MimeMessage.parseMimeMessage(message.byteInputStream(), false).apply { uid = "7" }, MessageDownloadState.FULL)
            checkNotNull(manager.update(initial.id) { it.copy(isFinishedSetup = true, inboxFolderId = id, autoExpandFolderId = id) })
            id
        }
        val search = LocalMessageSearch().apply { addAccountId(initial.id); addAllowedFolder(folder) }
        val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
        val state = Bundle()
        val original = Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
            val home = owner.get()
            val (adapter, row) = awaitRow(home, 41L)
            val fragment = home.supportFragmentManager.findFragmentById(R.id.message_list_container) as LegacyMessageListFragment
            fragment.onToggleMessageSelection(row)
            assertThat(adapter.selectedMessages).isEqualTo(listOf(row))
            owner.pause().stop().saveInstanceState(state)
            row
        }

        koin.get<MessageStoreManager>().getMessageStore(initial.id).setFolderExtraNumber(folder, "imapUidValidity", afterEpoch)
        val parcel = Parcel.obtain()
        val saved = try {
            parcel.writeBundle(state)
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(app.classLoader))
        } finally {
            parcel.recycle()
        }
        Robolectric.buildActivity(MessageHomeActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).postCreate(saved).resume().postResume().visible().use { owner ->
                val (adapter, row) = awaitRow(owner.get(), afterEpoch)
                assertThat(row.uniqueId).isEqualTo(original.uniqueId)
                assertThat(row.databaseId).isEqualTo(original.databaseId)
                assertThat(row.messageReference).isEqualTo(original.messageReference)
                assertThat(adapter.selectedMessages).isEqualTo(if (afterEpoch == original.uidValidity) listOf(row) else emptyList())
            }
    }

    private fun awaitRow(home: MessageHomeActivity, epoch: Long): Pair<MessageListAdapter, MessageListItem> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            val adapter = home.findViewById<RecyclerView>(R.id.message_list)?.adapter as? MessageListAdapter
            val row = adapter?.viewItems?.filterIsInstance<MessageListItem>()?.singleOrNull()
            if (adapter != null && row?.messageUid == "7" && row.uidValidity == epoch) return adapter to row
            Thread.sleep(4)
        }
        error("Home did not publish the synthetic row at UIDVALIDITY $epoch")
    }
}

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMailActionModeMotionTest : RobolectricTest() {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Host>
    private lateinit var host: Host
    private var previousScale = 1f
    private var stopped = false
    private var previousChoreographerState: Pair<Boolean, Duration>? = null

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        host = controller.get()
        // visible() can leave the initial window traversal queued in a paused looper.
        // Admit motion only after the same window/lifecycle gates used by ToolbarFade.
        val looper = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
        repeat(32) { if (!hasReadyToolbarWindow()) looper.runOneTask() }
        assertTrue("Toolbar must be attached before exercising its fade", host.toolbar.isAttachedToWindow)
        assertTrue("Toolbar ancestors must be shown before exercising its fade", host.toolbar.isShown)
        assertEquals(View.VISIBLE, host.toolbar.windowVisibility)
        assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        host.content.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
        )
        host.content.layout(0, 0, 600, 900)
        previousScale = Settings.Global.getFloat(
            host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        )
        // Looper PAUSED does not stop Choreographer from advancing the clock itself.
        previousChoreographerState = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_STEP_MILLIS))
        ShadowChoreographer.setPaused(true)
    }

    @After
    fun tearDown() {
        try {
            if (!stopped) controller.pause().stop()
            controller.destroy()
        } finally {
            try {
                Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
            } finally {
                previousChoreographerState?.let { (paused, frameDelay) ->
                    try { ShadowChoreographer.setFrameDelay(frameDelay) }
                    finally { ShadowChoreographer.setPaused(paused) }
                }
            }
        }
    }

    @Test
    fun `zero system scale settles selection and restored toolbar immediately`() {
        scale(0f)
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(callback)!!
        assertEquals(1f, incoming().alpha, 0f)
        mode.finish()
        assertEquals(1, callback.destroyed)
        assertEquals(1f, host.toolbar.alpha, 0f)
        assertEquals(1, host.content.childCount)
    }

    @Test
    fun `half system scale completes incoming fade once without double scaling`() {
        scale(0.5f)
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(0f, entering.alpha, 0f)
        idle(40)
        assertTrue("Expected partial fade at 40ms, alpha=${entering.alpha}", entering.alpha > 0f && entering.alpha < 1f)
        idle(30)
        assertTrue("Expected partial fade at 70ms, alpha=${entering.alpha}", entering.alpha > 0f && entering.alpha < 1f)
        idle(40)
        assertEquals(1f, entering.alpha, 0f)
        mode.finish()
    }

    @Test
    fun `rapid replacement cancels old fade without changing new toolbar alpha`() {
        scale(1f)
        val modes = NativeMailActionMode.Controller(host) { host.toolbar }
        val firstCallback = SelectionCallback()
        modes.start(firstCallback)!!
        val outgoing = incoming()
        idle(32)
        val replacement = modes.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(1, firstCallback.destroyed)
        assertEquals(1f, outgoing.alpha, 0f)
        assertEquals(0f, entering.alpha, 0f)
        assertEquals(View.GONE, host.toolbar.visibility)
        idle(200)
        assertEquals(1f, entering.alpha, 0f)
        replacement.finish()
        assertEquals(0f, host.toolbar.alpha, 0f)
        idle(200)
        assertEquals(1f, host.toolbar.alpha, 0f)
    }

    @Test
    fun `owner stop restores original alpha while finish callbacks remain immediate`() {
        scale(1f)
        host.toolbar.alpha = 0.8f
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(callback)!!
        mode.finish()
        assertEquals(1, callback.destroyed)
        assertEquals(0f, host.toolbar.alpha, 0f)
        controller.pause().stop()
        stopped = true
        assertEquals(0.8f, host.toolbar.alpha, 0f)
        idle(200)
        assertEquals(0.8f, host.toolbar.alpha, 0f)
        assertEquals(1, callback.destroyed)
    }

    @Test
    fun `detached incoming surface restores its alpha and stops frame ownership`() {
        scale(1f)
        val mode = NativeMailActionMode.Controller(host) { host.toolbar }.start(SelectionCallback())!!
        val entering = incoming()
        assertEquals(0f, entering.alpha, 0f)
        host.content.removeView(entering)
        assertEquals(1f, entering.alpha, 0f)
        idle(200)
        assertEquals(1f, entering.alpha, 0f)
        mode.finish()
    }

    private fun hasReadyToolbarWindow(): Boolean =
        host.toolbar.isAttachedToWindow && host.toolbar.isShown &&
            host.toolbar.windowVisibility == View.VISIBLE &&
            host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun scale(value: Float) {
        assertTrue(Settings.Global.putFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value))
        assertEquals(value, Settings.Global.getFloat(host.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, -1f), 0f)
        assertEquals(value > 0f, ValueAnimator.areAnimatorsEnabled())
    }

    private fun incoming(): View = (0 until host.content.childCount)
        .map(host.content::getChildAt).single { it !== host.toolbar }

    private fun idle(millis: Long) {
        require(millis >= 0L)
        val start = SystemClock.uptimeMillis()
        var remaining = millis
        while (remaining > 0L) {
            val step = minOf(FRAME_STEP_MILLIS, remaining)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("Frame stepping must not advance extra time", millis, SystemClock.uptimeMillis() - start)
    }

    private companion object {
        const val FRAME_STEP_MILLIS = 16L
    }

    private class SelectionCallback : ActionMode.Callback {
        var destroyed = 0
        override fun onCreateActionMode(mode: ActionMode, menu: Menu) = true
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = true
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(mode: ActionMode) { destroyed++ }
    }
}
