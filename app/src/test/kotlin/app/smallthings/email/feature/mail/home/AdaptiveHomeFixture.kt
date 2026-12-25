package app.smallthings.email.legacy.activity

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.backend.LaunchBackend.HomeKey
import app.smallthings.email.backend.LaunchBackend.HomeRoute
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FEED
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FEED_DIVIDER
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FOLDERS
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FOLDER_DIVIDER
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.READER
import app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

/** Mirror MessageHomeActivity's adaptive host and native-handle lifetime in synthetic windows. */
internal fun FragmentActivity.mountAdaptiveMailWindow(): AdaptiveMailPanes {
    setContentView(R.layout.split_message_list)
    val panes = requireNotNull(findViewById<AdaptiveMailPanes>(R.id.container))
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { panes.release() }
    })
    return panes
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1200dp-h600dp-land-mdpi")
class AdaptiveMailPanesTest {
    @Test
    fun independentlyDragBothDividersAndRestoreAfterReinflating() = withActivity { activity ->
        val panes = activity.mount()
        val folders = panes.part(R.id.adaptive_folder_rail)
        val feed = panes.part(R.id.message_list_container)
        val reader = panes.part(R.id.message_view_container)
        val folderDivider = panes.part(R.id.folder_rail_divider)
        val feedDivider = panes.part(R.id.message_list_divider)

        assertEquals(0, folders.left)
        assertEquals(folders.right, folderDivider.left)
        assertEquals(folderDivider.right, feed.left)
        assertEquals(feed.right, feedDivider.left)
        assertEquals(feedDivider.right, reader.left)
        assertEquals(1200, reader.right)

        val initialFolder = folders.width
        val initialFeed = feed.width
        // Touch can acquire the narrow separator just outside its painted bounds.
        panes.drag(folderDivider.left - 8, 35)
        assertEquals(initialFolder + 35, folders.width)
        assertEquals(initialFeed, feed.width)
        panes.drag(feedDivider.left + feedDivider.width / 2, 50)
        assertEquals(initialFolder + 35, folders.width)
        assertEquals(initialFeed + 50, feed.width)
        val widths = panes.savedWidths()
        panes.release()

        val reopened = activity.mount()
        try {
            reopened.restoreWidths(widths)
            reopened.place(1200, 600)
            assertEquals(initialFolder + 35, reopened.part(R.id.adaptive_folder_rail).width)
            assertEquals(initialFeed + 50, reopened.part(R.id.message_list_container).width)
        } finally {
            reopened.release()
        }
    }

    @Test
    fun bothRtlDividersSupportKeyboardAndAccessibilityResizing() = withActivity { activity ->
        val panes = activity.mount(rtl = true)
        try {
            val folders = panes.part(R.id.adaptive_folder_rail)
            val feed = panes.part(R.id.message_list_container)
            val reader = panes.part(R.id.message_view_container)
            assertEquals(0, reader.left)
            assertEquals(1200, folders.right)

            for ((dividerId, resized) in listOf(R.id.folder_rail_divider to folders, R.id.message_list_divider to feed)) {
                val divider = panes.part(dividerId)
                assertFalse(divider.contentDescription.isNullOrBlank())
                assertTrue(divider.isFocusable)
                assertTrue(divider.requestFocusFromTouch())
                val initial = resized.width
                assertTrue(divider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
                divider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
                panes.place(1200, 600)
                assertTrue(resized.width > initial)
                val afterKey = resized.width
                val actions = divider.createAccessibilityNodeInfo().actionList.map { it.id }
                assertTrue(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actions)
                assertTrue(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actions)
                assertTrue(divider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
                panes.place(1200, 600)
                assertTrue(resized.width < afterKey)
                assertTrue(divider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                panes.place(1200, 600)
                assertEquals(afterKey, resized.width)
            }
        } finally {
            panes.release()
        }
    }

    @Test
    fun drawerlessSearchKeepsBothPanesButNoEmptyRailOrFolderResizeTarget() = withActivity { activity ->
        for (rtl in listOf(false, true)) {
            val panes = activity.mount(rtl = rtl)
            try {
                val rail = panes.part(R.id.adaptive_folder_rail)
                val folderDivider = panes.part(R.id.folder_rail_divider)
                val feed = panes.part(R.id.message_list_container)
                val feedDivider = panes.part(R.id.message_list_divider)
                val reader = panes.part(R.id.message_view_container)
                val rememberedRail = rail.width
                panes.folderRailEnabled = false
                panes.place(1200, 600)

                assertTrue(panes.isSplit)
                assertEquals(View.GONE, rail.visibility)
                assertEquals(View.GONE, folderDivider.visibility)
                assertFalse(folderDivider.requestFocusFromTouch())
                assertEquals(1200, feed.width + feedDivider.width + reader.width)
                if (rtl) assertEquals(1200, feed.right) else assertEquals(0, feed.left)
                val oldFeed = feed.width
                assertTrue(feedDivider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                panes.place(1200, 600)
                assertTrue(feed.width > oldFeed)

                panes.folderRailEnabled = true
                panes.place(1200, 600)
                assertEquals(rememberedRail, rail.visibleWidth)
                assertTrue(folderDivider.isShown)
            } finally {
                panes.release()
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h720dp-port-mdpi")
    fun compactFeedAndReaderUseWholeViewportAndRetainWidePreferences() = withActivity { activity ->
        val panes = activity.mount()
        try {
            panes.restoreWidths(floatArrayOf(90f, 350f))
            panes.place(1200, 600)
            val original = panes.savedWidths()
            val feed = panes.part(R.id.message_list_container)
            val reader = panes.part(R.id.message_view_container)
            for (isReader in listOf(false, true)) {
                panes.showCompactReader = isReader
                // An open IME can leave a portrait body shorter than its width.
                panes.place(360, 280)
                assertEquals(if (isReader) 0 else 360, feed.visibleWidth)
                assertEquals(if (isReader) 360 else 0, reader.visibleWidth)
                assertEquals(0, panes.part(R.id.adaptive_folder_rail).visibleWidth)
                for (id in listOf(R.id.folder_rail_divider, R.id.message_list_divider)) {
                    val divider = panes.part(id)
                    assertEquals(0, divider.visibleWidth)
                    assertFalse(divider.isShown && divider.isFocusable)
                }
            }
            panes.place(1200, 600)
            assertArrayEquals(original, panes.savedWidths(), 0f)
            assertEquals(90, panes.part(R.id.adaptive_folder_rail).width)
            assertEquals(350, feed.width)
        } finally {
            panes.release()
        }
    }

    private fun AppCompatActivity.mount(rtl: Boolean = false): AdaptiveMailPanes {
        setContentView(R.layout.split_message_list)
        return requireNotNull(findViewById<AdaptiveMailPanes>(R.id.container)).apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            place(1200, 600)
        }
    }

    private fun AdaptiveMailPanes.part(id: Int): View = requireNotNull(findViewById<View>(id))

    private val View.visibleWidth: Int get() = if (isShown) width else 0

    private fun AdaptiveMailPanes.place(width: Int, height: Int) {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private fun AdaptiveMailPanes.drag(start: Int, delta: Int) {
        val down = SystemClock.uptimeMillis()
        val events = listOf(
            MotionEvent.ACTION_DOWN to start,
            MotionEvent.ACTION_MOVE to start + delta,
            MotionEvent.ACTION_UP to start + delta,
        )
        for ((action, x) in events) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), height / 2f, 0)
            try {
                assertTrue(dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        place(width, height)
    }

    private fun withActivity(block: (AppCompatActivity) -> Unit) {
        Robolectric.buildActivity(AppCompatActivity::class.java).use { host ->
            host.get().setTheme(R.style.Theme_Email_Light)
            host.setup()
            block(host.get())
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeChooserShortcutTest {
    @Test fun hardwareShortcutsLeaveTheBrowsedMailboxAloneUntilThePickerCloses() {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val graph = GlobalContext.get()
        val manager = graph.get<LegacyAccountManager>()
        val email = "chooser@example.invalid"
        val account = graph.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = email, identities = listOf(Identity(email = email)),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        val folder = runBlocking {
            manager.create(account)
            val store = graph.get<MessageStoreManager>().getMessageStore(account.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            checkNotNull(manager.update(account.id) { it.copy(isFinishedSetup = true, inboxFolderId = id, autoExpandFolderId = id) })
            id
        }
        val search = LocalMessageSearch().apply { addAccountId(account.id); addAllowedFolder(folder) }
        val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
        Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
            owner.windowFocusChanged(true)
            val home = owner.get()
            val host = home.findViewById<ViewGroup>(android.R.id.content)
            val drawer = ReflectionHelpers.getField<NavigationDrawer>(home, "navigationDrawer")
            val list = home.supportFragmentManager.findFragmentById(R.id.message_list_container) as LegacyMessageListFragment
            fun sort() = ReflectionHelpers.getField<Any>(list, "sortType")
            fun key(code: Int) {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    home.dispatchKeyEvent(KeyEvent(action, code))
                }
            }

            val drawerModel = home.getViewModel<DrawerViewModel>()
            await { host.hasWindowFocus() && host.width > 0 && drawerModel.state.value.accounts.size == 2 &&
                drawerModel.state.value.selectedAccountId == account.id }
            drawer.open()
            await { drawer.isOpen && host.childCount > 1 && host.getChildAt(host.childCount - 1).hasFocus() }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val original = sort()
            key(KeyEvent.KEYCODE_O)
            assertThat(sort()).isEqualTo(original)
            assertThat(drawer.isOpen).isTrue()
            key(KeyEvent.KEYCODE_ESCAPE)
            await { !drawer.isOpen }
            key(KeyEvent.KEYCODE_O)
            assertThat(sort()).isNotEqualTo(original)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Home chooser failed to reach its next state" }
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            Thread.sleep(4)
        }
    }
}

class MailAdaptivePanesTest {
    private val panes = MailAdaptivePanes()

    @Test
    fun keyboardHeightDoesNotTriggerLandscapeAndLargeTypeRaisesThreshold() {
        assertFalse(panes.layout(400, 240, 1f, 1f, false, true, false, true))
        assertEquals(400, panes.width(READER))
        assertEquals(0, panes.width(FEED))
        assertEquals(-1, panes.hitDivider(67, 1, true))
        assertFalse(MailAdaptivePanes.usesSplit(2519, 3000, 2f, 1.5f, false))
        assertTrue(MailAdaptivePanes.usesSplit(2520, 3000, 2f, 1.5f, false))
        assertFalse(MailAdaptivePanes.usesSplit(1200, 0, 1f, 1f, true))
    }

    @Test
    fun hidingRailCancelsDragAndPreservesBothPreferences() {
        panes.restoreWidths(94f, 350f)
        panes.restoreWidths(Float.NaN, -1f)
        panes.layout(1200, 800, 1f, 1f, false, false, true, true)
        panes.beginDrag(FOLDER_DIVIDER, 94)
        panes.layout(1200, 800, 1f, 1f, false, false, true, false)
        panes.dragTo(148)
        panes.nudge(FOLDER_DIVIDER, 30)
        assertEquals(0, panes.width(FOLDERS))
        assertEquals(0, panes.width(FOLDER_DIVIDER))
        assertEquals(-1, panes.hitDivider(94, 1, true))
        panes.nudge(FEED_DIVIDER, 10)
        panes.layout(1200, 800, 1f, 1f, false, false, true, true)
        assertArrayEquals(floatArrayOf(94f, 360f), panes.savedWidths(), 0f)
    }

    @Test
    fun mirroredPointerAndTouchTargetsAndDragUsePhysicalPixels() {
        panes.layout(2400, 1600, 2f, 1f, true, false, true, true)
        val start = panes.left(FEED_DIVIDER)
        assertEquals(0, panes.left(READER))
        assertEquals(-1, panes.hitDivider(start - 20, 1, false))
        assertEquals(FEED_DIVIDER, panes.hitDivider(start - 20, 1, true))
        assertEquals(-1, panes.hitDivider(start, 1600, true))
        panes.beginDrag(FEED_DIVIDER, start)
        panes.dragTo(start + 12)
        panes.dragTo(start + 32)
        panes.endDrag()
        assertArrayEquals(floatArrayOf(64f, 304f), panes.savedWidths(), 0f)
    }

    @Test
    fun tinyLandscapeWindowsContainEveryPartAfterExtremeNudges() {
        for (width in 1..900) {
            assertTrue(panes.layout(width, 1, 1f, 3f, false, false, true, true))
            for (divider in listOf(FOLDER_DIVIDER, FEED_DIVIDER)) {
                panes.nudge(divider, Int.MAX_VALUE)
                panes.nudge(divider, Int.MIN_VALUE)
            }
            var edge = 0
            for (part in FOLDERS..READER) {
                assertEquals(edge, panes.left(part))
                assertTrue(panes.width(part) >= 0)
                edge += panes.width(part)
            }
            assertEquals(width, edge)
        }
    }
}

class MessageHomeAccountSelectorTest {
    private val firstAccount = UiFakeLegacyAccount.create(AccountIdFactory.create())
    private val secondAccount = UiFakeLegacyAccount.create(AccountIdFactory.create())
    private val accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount))

    @Test
    fun `single-account search should replace current account`() {
        val search = LocalMessageSearch().apply {
            addAccountId(secondAccount.id)
        }

        val account = search.resolveAccount(
            currentAccount = firstAccount,
            accountManager = accountManager,
        )

        assertThat(account).isSameInstanceAs(secondAccount)
    }
}

class MessageHomeActivityTest {
    @Test
    fun shortcutWireKeepsPhysicalKeysAndRecipientsSeparate() {
        fun key(mode: DisplayMode, reader: Boolean, physical: Int, scalar: Int) =
            LaunchBackend.homeKey(mode.wire, reader, physical, scalar)
        assertThat(key(DisplayMode.MESSAGE_LIST, true, 1, 'r'.code)).isEqualTo(HomeKey.LIST_DELETE)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 1, 0)).isEqualTo(HomeKey.READER_DELETE)
        assertThat(key(DisplayMode.SPLIT_VIEW, false, 0, 'd'.code)).isEqualTo(HomeKey.CONSUME)
        assertThat(key(DisplayMode.SPLIT_VIEW, true, 0, 'a'.code)).isEqualTo(HomeKey.REPLY_ALL)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 0, 'r'.code)).isEqualTo(HomeKey.REPLY)
        assertThat(key(DisplayMode.MESSAGE_VIEW, true, 2, 'd'.code)).isEqualTo(HomeKey.PREVIOUS_ARROW)
        assertThat(key(DisplayMode.SPLIT_VIEW, true, 3, 'd'.code)).isEqualTo(0)
        assertThat(key(DisplayMode.MESSAGE_LIST, true, 0, 0x10064)).isEqualTo(0)
        assertThat(LaunchBackend.homeKey(-1, true, 1, 0)).isEqualTo(0)
    }

    @Test
    fun toolbarAndBackKeepDifferentPriorities() {
        fun route(toolbar: Boolean, pane: DisplayMode, search: Boolean) = LaunchBackend.homeRoute(
            toolbar, pane.wire, true, false, true, false, search, false, true, false,
        )
        assertThat(route(false, DisplayMode.MESSAGE_VIEW, true)).isEqualTo(HomeRoute.LIST)
        assertThat(route(true, DisplayMode.MESSAGE_VIEW, true)).isEqualTo(HomeRoute.BACK)
        assertThat(route(false, DisplayMode.SPLIT_VIEW, true)).isEqualTo(HomeRoute.COLLAPSE)
        assertThat(route(false, DisplayMode.SPLIT_VIEW, false)).isEqualTo(HomeRoute.PLACEHOLDER)
        assertThat(route(true, DisplayMode.SPLIT_VIEW, false)).isEqualTo(HomeRoute.OPEN_DRAWER)
    }

    @Test
    fun `restoring a compact list into a wide host shows both panes`() {
        assertThat(MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_LIST,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = false,
            split = true,
        )).isEqualTo(DisplayMode.SPLIT_VIEW)
    }

    @Test
    fun `first launch of a deep link in a wide host keeps the mailbox visible`() {
        assertThat(MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = true,
            split = true,
        )).isEqualTo(DisplayMode.SPLIT_VIEW)
    }

    @Test
    fun `first launch with message reference shows message view`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }

    @Test
    fun `first launch without message reference shows message list`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = null,
            isRestoring = false,
            hasMessageView = false,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored message view falls back to message list when message view is missing`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_VIEW,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored message view remains selected when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_VIEW,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }

    @Test
    fun `restored message list remains selected when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.MESSAGE_LIST,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored split view ignores intent message reference when message view is missing`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.SPLIT_VIEW,
            isRestoring = true,
            hasMessageView = false,
            hasMessageReference = true,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_LIST)
    }

    @Test
    fun `restored split view shows message view when message view exists`() {
        // Act
        val testSubject = MessageHomeActivity.resolveDisplayMode(
            savedMode = DisplayMode.SPLIT_VIEW,
            isRestoring = true,
            hasMessageView = true,
            hasMessageReference = false,
        )

        // Assert
        assertThat(testSubject).isEqualTo(DisplayMode.MESSAGE_VIEW)
    }
}
