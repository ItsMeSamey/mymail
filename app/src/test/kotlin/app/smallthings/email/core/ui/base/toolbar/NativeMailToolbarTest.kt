package app.smallthings.email.legacy.ui.toolbar

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Rect
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.messageview.ReaderToggleIcons
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.ConscryptMode
import smallthingz.ui.animation.view.ViewColorTransition
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import smallthingz.ui.components.NativeDecorativeIconView
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.dropdown.DropDownDrawer
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.text.view.ParagraphView

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMailToolbarTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private var previousChoreographerState: Pair<Boolean, Duration>? = null
    @get:org.junit.Rule val testName = org.junit.rules.TestName()
    private val homeFixture get() = testName.methodName.startsWith("homeChooser")
    private var originalScale: Float? = null
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var toolbar: NativeMailToolbar

    @Before fun setUp() {
        // Own virtual frames before native controls schedule their recurring work.
        previousChoreographerState = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        if (homeFixture) {
            originalScale = org.robolectric.RuntimeEnvironment.getApplication().resources.configuration.fontScale
            org.robolectric.RuntimeEnvironment.setFontScale(2f)
        }
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(if (homeFixture) app.smallthings.email.android.provider.TbThemeProvider().appThemeResourceId
            else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
        // Bootstrap the empty window, then keep native frame time under test control.
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(true)
        }
        if (homeFixture) {
            activity.setContentView(R.layout.message_list)
            toolbar = activity.findViewById(R.id.toolbar)
        } else {
            toolbar = NativeMailToolbar(activity)
            activity.setContentView(toolbar)
        }
        activity.setSupportActionBar(toolbar)
        if (homeFixture) repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) } else drain()
        assertTrue("Toolbar must be attached", toolbar.isAttachedToWindow)
        assertTrue("Toolbar ancestors must be shown", toolbar.isShown)
        assertEquals("Toolbar window must be visible", View.VISIBLE, toolbar.windowVisibility)
        assertTrue("Toolbar window must have focus", toolbar.hasWindowFocus())
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "notnight")
    @Test fun homeChooserKeyboardTraversesFromInboxAndReturnsToOpener() = exerciseHomeChooser(false)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "night")
    @Test fun homeChooserReportsCurrentIndividualUnifiedAndExpandedState() = exerciseHomeChooser(true)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ar-ldrtl-notnight")
    @Test fun homeChooserArabicFolderIdentityAndKeyboard() = exerciseHomeChooser(false)

    private fun exerciseHomeChooser(semantics: Boolean) {
        assertEquals(2f, activity.resources.configuration.fontScale, 0f)
        assertEquals(semantics, activity.reverbUiEnvironment().darkTheme)
        val unified = UnifiedDisplayAccount(0, 0, false)
        val first = MailDisplayAccount(AccountIdFactory.create(), "Work", "one@example.invalid", 0,
            hasAutoExpandFolder = false, unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val second = first.copy(id = AccountIdFactory.create(), email = "two@example.invalid")
        val inbox = MailDisplayFolder(second.id, Folder(182L, "same", FolderType.REGULAR, false),
            false, 101, 2, "/")
        val another = inbox.copy(folder = inbox.folder.copy(id = Long.MAX_VALUE), unreadMessageCount = 0)
        val foreign = inbox.copy(accountId = first.id)
        val placeholder = inbox.copy(folder = inbox.folder.copy(id = 0L), isPlaceholder = true)
        val data = MutableStateFlow(DrawerContract.State(accounts = persistentListOf(unified, first, second),
            selectedAccountId = second.id, selectedFolderId = another.folderId,
            folders = persistentListOf(inbox, another, foreign, placeholder)))
        val vm = org.mockito.kotlin.mock<DrawerViewModel>()
        org.mockito.kotlin.whenever(vm.state).thenReturn(data)
        org.mockito.kotlin.whenever(vm.effect).thenReturn(MutableSharedFlow())
        org.koin.core.context.startKoin {
            modules(org.koin.dsl.module { single { vm } })
        }
        try {
            val drawer = DropDownDrawer(activity, {}, { _, _ -> }, {}, {}, {}, toolbar)
            fun verifyProjection(field: String) {
                val expected = System.getProperty("smallthingz.requireNativeMenu")?.toBooleanStrict() ?: return
                val menu = drawer.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(drawer)
                val getter = menu.javaClass.declaredMethods.singleOrNull { it.name.startsWith("getUsesPortableMenu") }
                assertEquals("Expected backend for the retail toolbar's $field", expected, getter?.invoke(menu) == true)
            }
            val bar = checkNotNull(activity.supportActionBar)
            bar.setDisplayHomeAsUpEnabled(true)
            bar.setHomeAsUpIndicator(android.R.drawable.ic_menu_revert)
            toolbar.navigationContentDescription = activity.getString(R.string.mcp_select_account)
            toolbar.setNavigationOnClickListener { drawer.open() }
            toolbar.title = "Synthetic folder"
            drawer.selectAccount(second.id)
            drawer.unlock()
            repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            val account = (toolbar.navigationAnchor as NativeTopBarAction).accessibilityAction
            val folder = toolbar.folderAnchor
            fun node(v: View) = AccessibilityNodeInfoCompat.wrap(v.createAccessibilityNodeInfo())
            fun checkMenu(v: View, expanded: Boolean) {
                val info = if (!drawer.isOpen) {
                    node(v)
                } else {
                    val host = activity.findViewById<FrameLayout>(android.R.id.content)
                    val coveredContent = generateSequence(v) { it.parent as? View }.first { it.parent === host }
                    assertEquals("The open modal isolates its covered Home content",
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, coveredContent.importantForAccessibility)
                    // The modal suppresses framework node creation for a covered trigger. Inspect the live
                    // installed delegate using a framework node without making the trigger accessible underneath.
                    val delegate = checkNotNull(ViewCompat.getAccessibilityDelegate(v))
                    AccessibilityNodeInfoCompat.wrap(android.view.accessibility.AccessibilityNodeInfo.obtain(v)).also {
                        delegate.onInitializeAccessibilityNodeInfo(v, it)
                    }
                }
                assertTrue(info.canOpenPopup())
                assertEquals(if (expanded) AccessibilityNodeInfoCompat.EXPANDED_STATE_FULL
                    else AccessibilityNodeInfoCompat.EXPANDED_STATE_COLLAPSED, info.expandedState)
            }
            fun key(rootView: View, keyCode: Int, shift: Boolean = false) {
                val inputRoot = checkNotNull(ReflectionHelpers.callInstanceMethod<Any>(rootView, "getViewRootImpl"))
                val down = SystemClock.uptimeMillis()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val event = KeyEvent(down, SystemClock.uptimeMillis(), action, keyCode, 0,
                        if (shift) KeyEvent.META_SHIFT_ON else 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,
                        0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
                    ReflectionHelpers.callInstanceMethod<Unit>(inputRoot, "dispatchInputEvent",
                        ReflectionHelpers.ClassParameter.from(android.view.InputEvent::class.java, event))
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                }
            }
            val decor = activity.window.decorView
            fun tabTo(view: View, backwards: Boolean = false) {
                repeat(12) {
                    if (decor.findFocus() === view) return
                    key(decor, KeyEvent.KEYCODE_TAB, backwards)
                }
                assertSame("Home Tab reaches requested anchor", view, decor.findFocus())
            }
            fun awaitWindow(description: String, ready: () -> Boolean) {
                repeat(32) {
                    if (ready()) return
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                }
                assertTrue(description, ready())
            }
            fun popup(paneTitle: Int): ViewGroup {
                val host = activity.findViewById<FrameLayout>(android.R.id.content)
                val label = activity.getString(paneTitle)
                fun current() = (0 until host.childCount).map(host::getChildAt).filterIsInstance<ViewGroup>()
                    .singleOrNull { it.accessibilityPaneTitle == label }
                awaitWindow("The default chooser must mount in Home's window") {
                    current()?.let { it.isAttachedToWindow && it.isLaidOut && it.hasWindowFocus() } == true
                }
                return checkNotNull(current()).also { assertSame(decor.windowToken, it.windowToken) }
            }
            fun dismiss(panel: ViewGroup, opener: View, rowTitle: Int) {
                val label = activity.getString(rowTitle)
                fun command() = descendants(panel)
                    .singleOrNull { it.isFocusable && it.contentDescription == label && node(it).contentDescription == label }
                awaitWindow("Final chooser action must be visible and focusable") { command() != null }
                val row = checkNotNull(command())
                var steps = 0
                while (panel.findFocus() !== row && steps++ < 12) key(decor, KeyEvent.KEYCODE_TAB)
                assertSame("Keyboard reaches final chooser action", row, panel.findFocus())
                assertTrue(row.isShown && row.getGlobalVisibleRect(Rect()))
                key(decor, KeyEvent.KEYCODE_ESCAPE)
                awaitWindow("Escape must retire only the chooser") { !panel.isAttachedToWindow && !drawer.isOpen }
                assertTrue("Home must retain its window focus", decor.hasWindowFocus())
                assertSame(opener, decor.findFocus())
            }
            try {
                if (semantics) {
                    assertEquals(activity.getString(R.string.home_manage_account_label, second.name, second.email),
                        node(account).stateDescription?.toString())
                    checkMenu(account, false)
                    checkMenu(folder, false)
                }
                assertFalse("Home toolbar should allow keyboard focus", toolbar.touchscreenBlocksFocus)
                assertFalse(toolbar.isKeyboardNavigationCluster)
                val listPage = androidx.fragment.app.Fragment(android.R.layout.simple_list_item_1)
                activity.supportFragmentManager.beginTransaction().replace(R.id.message_list_container, listPage).commitNow()
                val row = listPage.requireView().apply { isFocusableInTouchMode = true }
                repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
                assertTrue(row.requestFocusFromTouch())
                assertSame(row, decor.findFocus())
                tabTo(account)
                key(decor, KeyEvent.KEYCODE_ENTER)
                val accounts = popup(R.string.navigation_drawer_dropdown_avount_view_selection_title)
                verifyProjection("accountMenu")
                if (semantics) { checkMenu(account, true); checkMenu(folder, false) }
                dismiss(accounts, account, R.string.add_account_action)
                if (semantics) checkMenu(account, false)
                tabTo(folder)
                key(decor, KeyEvent.KEYCODE_ENTER)
                val folders = popup(R.string.choose_folder_title)
                verifyProjection("folderMenu")
                if (semantics) { checkMenu(folder, true); checkMenu(account, false) }
                dismiss(folders, folder, R.string.navigation_drawer_dropdown_action_manage_folders)
                key(decor, KeyEvent.KEYCODE_ENTER)
                val reopened = popup(R.string.choose_folder_title)
                fun choices(): List<ViewGroup> {
                    val wheel = reopened.getChildAt(1) as ViewGroup
                    return (0 until wheel.childCount).map(wheel::getChildAt).filterIsInstance<ViewGroup>().sortedBy { it.top }
                }
                awaitWindow("Both current-account folder rows must be exposed") {
                    choices().size == 2 && choices().all { it.width > 0 }
                }
                val visible = choices()
                assertEquals(listOf(true, false), visible.map { node(it).isSelected })
                assertEquals(listOf("same", "same"), visible.map { node(it).contentDescription.toString() })
                assertTrue(visible.all { descendants(it).any { child -> child is android.widget.ImageView && child.drawable != null } })
                val expectedCounts = listOf(activity.getString(R.string.home_folder_unread_count, 101),
                    activity.getString(R.string.home_folder_starred_count, 2)).joinToString(", ")
                assertEquals(expectedCounts, node(visible.last()).stateDescription.toString())
                key(decor, KeyEvent.KEYCODE_DPAD_DOWN)
                activity.onBackPressedDispatcher.onBackPressed()
                org.mockito.kotlin.verify(vm).event(DrawerContract.Event.OnFolderClick(inbox))
                awaitWindow("Back releases the folder chooser") { !drawer.isOpen }
                drawer.selectAccount(unified.id)
                data.value = data.value.copy(selectedAccountId = unified.id)
                repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
                if (semantics) {
                    assertEquals(activity.getString(R.string.integrated_inbox_title), node(account).stateDescription)
                    checkMenu(folder, false)
                }
                drawer.lock()
                if (semantics) {
                    assertNull(node(account).stateDescription)
                    assertFalse(node(folder).canOpenPopup())
                }
            } finally { drawer.lock() }
        } finally {
            org.koin.core.context.stopKoin()
        }
    }

    @After fun tearDown() {
        try {
            if (::toolbar.isInitialized) toolbar.close()
        } finally {
            try {
                if (::controller.isInitialized) controller.pause().stop().destroy()
            } finally {
                originalScale?.let { org.robolectric.RuntimeEnvironment.setFontScale(it) }
                previousChoreographerState?.let { (paused, frameDelay) ->
                    try { ShadowChoreographer.setFrameDelay(frameDelay) }
                    finally { ShadowChoreographer.setPaused(paused) }
                }
            }
        }
    }

    private fun drain() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    @Test fun readerSenderUsesTheCurrentPaintThroughoutLiveThemeChanges() = withEnabledAnimations {
        val sender = app.smallthings.email.legacy.view.ReaderSenderHeading(activity) {}
        toolbar.setHeadingView(sender)
        val backdrop = toolbar.background as smallthingz.ui.graphics.NoiseDrawable
        val binding = ReflectionHelpers.getField<smallthingz.ui.components.NativeToolbarBackground>(toolbar, "backdrop")
        val motion = ReflectionHelpers.getField<ViewColorTransition>(binding, "motion")
        for (dark in listOf(true, false)) {
            activity.setTheme(if (dark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar
                else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
            val ui = activity.reverbUiEnvironment()
            assertEquals(dark, ui.darkTheme)
            toolbar.rebindEnvironment()
            val target = ui.appearance.toolbars.contentColor(ui.colors)
            val paints = mutableSetOf<Long>()
            // Retarget uses System.nanoTime(). Supply frames from that exact epoch to the retained owner.
            val state = ReflectionHelpers.getField<smallthingz.ui.animation.ColorTransition>(motion, "state")
            val start = requireNotNull(ReflectionHelpers.getField<Long?>(state, "lastFrame")) {
                "Attached toolbar must start a live palette transition"
            }
            var intermediate = false
            for (frame in 0..16) {
                android.view.Choreographer.getInstance().removeFrameCallback(motion)
                motion.doFrame(start + frame * 16_000_000L)
                intermediate = intermediate || motion.isInterpolating
                val surface = backdrop.paintedTextSurface
                paints.add(surface)
                assertEquals(smallthingz.ui.controls.textSurfaceForeground(surface, target), sender.sender.currentTextColor)
            }
            assertTrue("Must sample an interpolated frame", intermediate)
            assertFalse("Transition must settle", motion.isInterpolating)
            assertTrue("Attached toolbar must exercise a live palette transition", paints.size > 2)
            assertSame(backdrop, toolbar.background)
        }
    }

    private fun withEnabledAnimations(block: () -> Unit) {
        val resolver = activity.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val originalSetting = Settings.Global.getString(resolver, key)
        val originalScale = ValueAnimator.getDurationScale()
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        try {
            Settings.Global.putFloat(resolver, key, 1f)
            setter.invoke(null, 1f)
            resolver.notifyChange(Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
            block()
        } finally {
            Settings.Global.putString(resolver, key, originalSetting)
            setter.invoke(null, originalScale)
            resolver.notifyChange(Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun collapsedReaderToolbarMeasuresAndLaysOutWithoutWalkingTheCommandMenu() {
        val model = toolbar.menu as androidx.appcompat.view.menu.MenuBuilder
        activity.menuInflater.inflate(app.smallthings.email.android.R.menu.message_view_option_menu, model)
        val sender = app.smallthings.email.legacy.view.ReaderSenderHeading(activity) {}
        sender.bindSender("Ada", "ada@example.invalid")
        toolbar.setHeadingView(sender)
        toolbar.bindMenu(model)
        drain()

        val original = ReflectionHelpers.getField<ArrayList<androidx.appcompat.view.menu.MenuItemImpl>>(model, "mItems")
        assertTrue("The real reader menu must contain its actions", original.size >= 15)
        val observed = object : ArrayList<androidx.appcompat.view.menu.MenuItemImpl>(original) {
            var visits = 0
            override fun get(index: Int): androidx.appcompat.view.menu.MenuItemImpl {
                visits++
                return super.get(index)
            }
        }
        ReflectionHelpers.setField(model, "mItems", observed)
        try {
            for (width in listOf(580, 600, 620)) {
                toolbar.forceLayout()
                toolbar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
                toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
                assertTrue(sender.isShown)
            }
            assertEquals("A retained collapsed toolbar can identify its empty expanded owner directly", 0, observed.visits)
        } finally {
            ReflectionHelpers.setField(model, "mItems", original)
        }
    }

    @Test fun narrowReaderMovesOriginalDeleteToOverflowAndRestoresItOnResize() {
        val sender = app.smallthings.email.legacy.view.ReaderSenderHeading(activity) {}
        toolbar.setHeadingView(sender)
        toolbar.setNavigationIcon(android.R.drawable.ic_menu_revert)
        val model = toolbar.menu
        val dispatched = mutableListOf<MenuItem>()
        val item = model.add(Menu.NONE, R.id.delete, Menu.NONE, "Delete").apply {
            setIcon(android.R.drawable.ic_menu_delete)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { dispatched.add(it); true }
        }
        model.add("More").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        toolbar.bindMenu(model)
        drain()
        fun resize(dp: Int) {
            val width = (dp * activity.resources.displayMetrics.density).toInt()
            toolbar.layoutParams = toolbar.layoutParams.apply { this.width = width }
            toolbar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
            toolbar.layout(0, 0, width, toolbar.measuredHeight)
        }
        fun direct() = descendants(toolbar).filterIsInstance<NativeTopBarAction>().singleOrNull { it.id == R.id.delete && it.isShown }
        resize(320)
        val previous = requireNotNull(direct()).accessibilityAction
        resize(168)
        assertNull(direct())
        previous.performClick()
        assertTrue(dispatched.isEmpty())
        fun openDelete(): View {
            assertTrue(toolbar.showOverflowMenu())
            val menu = ReflectionHelpers.getField<NativeMailMenu>(toolbar, "popup")
            val root = ReflectionHelpers.getField<View>(menu, "popup")
            focusPopupRow(root, item.title)
            return root
        }
        fun enter(root: View, action: Int) = root.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))

        val first = openDelete()
        assertTrue(enter(first, KeyEvent.ACTION_DOWN))
        assertTrue(enter(first, KeyEvent.ACTION_UP))
        assertSame(item, dispatched.single())
        assertFalse(toolbar.isOverflowMenuShowing())

        controller.windowFocusChanged(true)
        val pending = openDelete()
        assertTrue(enter(pending, KeyEvent.ACTION_DOWN))
        resize(344)
        enter(pending, KeyEvent.ACTION_UP)
        assertSame(item, dispatched.single())
        assertFalse(toolbar.isOverflowMenuShowing())
        assertSame(item, model.findItem(R.id.delete))
        controller.windowFocusChanged(true)
        assertTrue(requireNotNull(direct()).accessibilityAction.performClick())
        assertEquals(2, dispatched.size)
        assertSame(item, dispatched.last())
    }

    private fun focusPopupRow(popup: View, title: CharSequence?): View {
        val main = shadowOf(Looper.getMainLooper())
        fun awaitWindow(ready: () -> Boolean) {
            repeat(32) {
                if (ready()) return
                main.idleFor(Duration.ofMillis(16))
            }
            assertTrue("Popup window did not become ready", ready())
        }
        awaitWindow { popup.isAttachedToWindow && popup.isLaidOut }
        val viewRoot = checkNotNull(ReflectionHelpers.callInstanceMethod<Any>(popup, "getViewRootImpl"))
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(true)
        awaitWindow { popup.hasWindowFocus() }
        val label = descendants(popup).filterIsInstance<ParagraphView>().single { it.getText() == title }
        val row = label.parent as View
        assertTrue(row.requestFocusFromTouch())
        assertSame(row, popup.findFocus())
        return row
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun search(collapse: Boolean = false): Pair<MenuItem, NativeSearchView> {
        val search = NativeSearchView(activity)
        val item = toolbar.menu.add(Menu.NONE, 31, Menu.NONE, "Search")
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or
            if (collapse) MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW else 0)
        item.actionView = search
        drain()
        return item to search
    }

    // Query the intentional AppCompat bridge around a real attached native popup.
    @SuppressLint("RestrictedApi")
    @Test fun nativeOverflowPendingIncludesShowingAndClearsWhenClosed() {
        toolbar.menu.add(Menu.NONE, 808, Menu.NONE, "Synthetic overflow")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        drain()
        assertFalse(toolbar.isOverflowMenuShowPending())
        assertTrue(toolbar.showOverflowMenu())
        assertTrue(toolbar.isOverflowMenuShowing())
        assertTrue(toolbar.isOverflowMenuShowPending())
        assertTrue(toolbar.hideOverflowMenu())
        assertFalse(toolbar.isOverflowMenuShowing())
        assertFalse(toolbar.isOverflowMenuShowPending())
    }

    @Test
    fun cancellingAPendingMenuKeyKeepsFocusAndAllowsTheNextActivation() {
        var calls = 0
        val item = toolbar.menu.add(Menu.NONE, 813, Menu.NONE, "Synthetic menu action")
        item.setOnMenuItemClickListener { calls++; true }
        NativeMailMenu(toolbar, toolbar.menu).use { menu ->
            menu.show()
            val popup = ReflectionHelpers.getField<View>(menu, "popup")
            val row = focusPopupRow(popup, item.title)
            fun send(action: Int) = popup.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))

            assertTrue(send(KeyEvent.ACTION_DOWN))
            row.cancelPendingInputEvents()
            send(KeyEvent.ACTION_UP)
            assertEquals(0, calls)
            assertTrue(menu.isShowing)
            assertSame(row, popup.findFocus())

            assertTrue(send(KeyEvent.ACTION_DOWN))
            assertTrue(send(KeyEvent.ACTION_UP))
            assertEquals(1, calls)
            assertFalse(menu.isShowing)
        }
    }

    @Test
    fun directlyAnchoredSortMenuShowsOnlyItsChoicesAndTheirCheckedState() {
        val sort = toolbar.menu.addSubMenu(Menu.NONE, 809, Menu.NONE, "Sort by")
        val date = sort.add(1, 810, Menu.NONE, "Date")
        val sender = sort.add(1, 811, Menu.NONE, "Sender")
        sort.setGroupCheckable(1, true, true)
        date.isChecked = true
        toolbar.menu.add(Menu.NONE, 812, Menu.NONE, "Root action")

        NativeMailMenu(toolbar, toolbar.menu, initialSubmenu = sort.item).use { menu ->
            menu.show()
            assertTrue(menu.isShowing)
            val root = ReflectionHelpers.getField<View>(menu, "popup")
            val labels = descendants(root).filterIsInstance<ParagraphView>().toList()
            assertEquals(listOf("Date", "Sender"), labels.map(ParagraphView::getText))
            assertTrue((labels.first().parent as View).createAccessibilityNodeInfo().isChecked)
            assertFalse((labels.last().parent as View).createAccessibilityNodeInfo().isChecked)

            sender.isChecked = true
            menu.rebind()
            assertFalse((labels.first().parent as View).createAccessibilityNodeInfo().isChecked)
            assertTrue((labels.last().parent as View).createAccessibilityNodeInfo().isChecked)
        }
    }

    @Test
    fun homeAndSelectionPromoteOneTrailingCommandAndKeepSortInMailboxActions() {
        fun checkMenu(resource: Int, command: Int, actionsLabel: Int) {
            val model = toolbar.menu
            model.clear()
            activity.menuInflater.inflate(resource, model)
            toolbar.bindMenu(model)
            drain()
            val promoted = descendants(toolbar).filterIsInstance<NativeTopBarAction>().single { it.id == command && it.isShown }
            val actions = ReflectionHelpers.getField<NativeTopBarAction>(toolbar, "overflow")
            val row = promoted.parent as ViewGroup
            assertSame(row, actions.parent)
            assertEquals(row.indexOfChild(promoted) - 1, row.indexOfChild(actions))
            assertEquals(activity.getString(actionsLabel), actions.accessibilityAction.createAccessibilityNodeInfo().contentDescription.toString())
            var clicks = 0
            model.findItem(command).setOnMenuItemClickListener { clicks++; true }
            promoted.accessibilityAction.performClick()
            assertEquals(1, clicks)
            actions.accessibilityAction.performClick()
            val menu = ReflectionHelpers.getField<NativeMailMenu>(toolbar, "popup")
            val pane = ReflectionHelpers.getField<View>(menu, "popup")
            val labels = descendants(pane).filterIsInstance<ParagraphView>().map { it.getText().toString() }.toList()
            assertFalse(labels.contains(model.findItem(command).title.toString()))
            if (command == R.id.home_settings) {
                assertEquals(1, labels.count { it == model.findItem(R.id.set_sort).title.toString() })
            }
            toolbar.hideOverflowMenu()
            drain()
        }
        checkMenu(R.menu.message_list_option_menu, R.id.home_settings, R.string.mailbox_actions_title)
        checkMenu(R.menu.message_list_context_menu, R.id.select_all, R.string.selected_message_actions_title)
    }

    @Test
    fun listOverflowAlignsActionIconsAndUsesErrorInkOnlyForDeletion() {
        activity.menuInflater.inflate(R.menu.message_list_option_menu, toolbar.menu)
        val overflowIds = setOf(R.id.select_all, R.id.mark_all_as_read, R.id.empty_trash)
        for (index in 0 until toolbar.menu.size()) {
            val item = toolbar.menu.getItem(index)
            item.isVisible = item.itemId in overflowIds
        }

        NativeMailMenu(toolbar, toolbar.menu).use { menu ->
            menu.show()
            assertTrue(menu.isShowing)
            val root = ReflectionHelpers.getField<View>(menu, "popup")
            val labels = descendants(root).filterIsInstance<ParagraphView>().toList()
            val strings = listOf(R.string.batch_select_all, R.string.mark_all_as_read, R.string.empty_trash_action)
            assertEquals(strings.map(activity::getString), labels.map(ParagraphView::getText))

            val palette = activity.reverbUiEnvironment().colors
            val ink = labels.map { label ->
                ReflectionHelpers.getField<ViewColorTransition>(label, "colorTransition").color(0)
            }
            assertEquals(listOf(palette.ink, palette.ink, palette.error), ink)

            val leadingIconBounds = labels.map { label ->
                val row = label.parent as ViewGroup
                row.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), 0)
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                val icon = descendants(row).filterIsInstance<ImageView>().single()
                assertTrue("Action icon must be present for ${label.getText()}", icon.drawable != null)
                assertTrue("Action icon must have a gap before its label", label.left > icon.right)
                listOf(icon.left, icon.right, label.left)
            }
            assertEquals(1, leadingIconBounds.distinct().size)
        }
    }

    @Test
    fun readerOverflowAndRefileActionsHaveIcons() {
        activity.menuInflater.inflate(R.menu.message_view_option_menu, toolbar.menu)
        val readerItems = (0 until toolbar.menu.size()).map(toolbar.menu::getItem)
        val refile = checkNotNull(toolbar.menu.findItem(R.id.refile).subMenu)
        val refileItems = (0 until refile.size()).map(refile::getItem)

        (readerItems + refileItems).forEach { item ->
            assertTrue("Action icon must be present for ${item.title}", item.icon != null)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navigationGlyphsRemainCenteredInsideInsetNativeBounds() {
        val bounds = android.graphics.Rect(20, 28, 44, 52)
        val glyphs = listOf(
            androidx.appcompat.graphics.drawable.DrawerArrowDrawable(activity).apply { progress = 1f },
            checkNotNull(androidx.appcompat.content.res.AppCompatResources.getDrawable(activity,
                app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons.Outlined.Menu)),
        )
        for (glyph in glyphs) for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            toolbar.navigationIcon = glyph
            toolbar.navigationContentDescription = "Synthetic Up"
            toolbar.setNavigationOnClickListener { }
            toolbar.layoutDirection = direction
            drain()
            val action = descendants(toolbar).filterIsInstance<NativeTopBarAction>().single { it.isShown }
            val bitmap = android.graphics.Bitmap.createBitmap(72, 80, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(bitmap)
                val saves = canvas.saveCount
                checkNotNull(action.iconPainter).invoke(canvas, bounds, android.graphics.Color.BLACK)
                assertEquals("Glyph rendering must restore the caller canvas", saves, canvas.saveCount)
                val ink = android.graphics.Rect()
                for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 0) ink.union(x, y, x + 1, y + 1)
                }
                assertFalse("Actual navigation glyph must render", ink.isEmpty)
                assertTrue("Glyph must remain inside its native bounds", bounds.contains(ink))
                assertEquals("Back and hamburger must share the native vertical center",
                    bounds.exactCenterY(), ink.exactCenterY(), 2f)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun menuProviderPreparationUpdatesNativeActionAndRetainsCommandCallback() {
        var enabled = true
        var callbacks = 0
        activity.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
                menu.add(Menu.NONE, 42, Menu.NONE, "Refresh").apply {
                    setIcon(android.R.drawable.ic_popup_sync)
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
            }
            override fun onPrepareMenu(menu: Menu) { menu.findItem(42)?.isEnabled = enabled }
            override fun onMenuItemSelected(item: MenuItem): Boolean {
                if (item.itemId != 42) return false
                callbacks++
                return true
            }
        })
        drain()
        val nativeAction = descendants(toolbar).filterIsInstance<NativeTopBarAction>()
            .first { it.id == 42 && it.isShown }.accessibilityAction
        assertTrue(toolbar.hasWindowFocus())
        assertTrue(nativeAction.performClick())
        assertEquals(1, callbacks)
        enabled = false
        activity.invalidateMenu()
        drain()
        assertFalse(toolbar.menu.findItem(42).isEnabled)
        nativeAction.performClick()
        assertEquals(1, callbacks)
        toolbar.menu.findItem(42).isEnabled = true
        drain()
        toolbar.menu.removeItem(42)
        // The old native button is still attached until the queued preparation runs.
        // Its callback must reject a removed/replaced authoritative MenuItem.
        nativeAction.performClick()
        assertEquals(1, callbacks)
    }

    @Test fun freshTapUsesReplacementButAnAdmittedPressCannotSwitchOwners() {
        val calls = mutableListOf<MenuItem>()
        val readerIcons = ReaderToggleIcons(activity)
        val unreadIcon = requireNotNull(readerIcons.forMessage(isRead = true))
        assertTrue(unreadIcon !== ReaderToggleIcons(activity).forMessage(isRead = true))
        fun addCommand(id: Int, title: String, order: Int = 0): MenuItem =
            toolbar.menu.add(Menu.NONE, id, order, title).apply {
                icon = readerIcons.forMessage(isRead = true)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener { calls.add(it); true }
            }
        val id = 42
        fun replace(title: String = "Mark unread"): MenuItem {
            toolbar.menu.removeItem(id)
            return addCommand(id, title)
        }
        addCommand(id, "Mark unread")
        drain()
        val action = descendants(toolbar).filterIsInstance<NativeTopBarAction>().single { it.id == id && it.isShown }
        fun bounds() = Rect(0, 0, action.width, action.height).also { toolbar.offsetDescendantRectToMyCoords(action, it) }
        var downTime = 0L
        fun touch(phase: Int) {
            val now = SystemClock.uptimeMillis()
            if (phase == MotionEvent.ACTION_DOWN) downTime = now
            val rect = bounds()
            assertTrue(!rect.isEmpty)
            val event = MotionEvent.obtain(downTime, now, phase, rect.exactCenterX(), rect.exactCenterY(), 0)
            try { toolbar.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun tap() { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }

        val second = replace()
        tap() // The presenter's posted render hasn't run.
        assertEquals(listOf(second), calls)

        touch(MotionEvent.ACTION_DOWN)
        val third = replace()
        drain() // Rebind the same native button while the prior press is held.
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf(second), calls)
        tap()
        assertEquals(listOf(second, third), calls)

        third.title = "Archive"
        tap() // The very same item changed meaning before its presentation changed.
        assertEquals(2, calls.size)
        drain()
        touch(MotionEvent.ACTION_DOWN)
        third.title = "Delete"
        touch(MotionEvent.ACTION_UP) // No presenter render between mutation and release.
        assertEquals(2, calls.size)
        drain()
        touch(MotionEvent.ACTION_DOWN)
        third.title = "Mark unread"
        drain() // Updating the presentation must retire the held press as well.
        touch(MotionEvent.ACTION_UP)
        assertEquals(2, calls.size)
        tap()
        assertEquals(listOf(second, third, third), calls)

        val neighbor = addCommand(43, "Another action", order = 1)
        replace()
        tap() // Changed allocation must settle before this coordinate can start an action.
        assertEquals(3, calls.size)
        toolbar.menu.removeItem(neighbor.itemId)
        val disabled = replace().apply { isEnabled = false }
        tap()
        assertEquals(3, calls.size)
        disabled.isEnabled = true
        replace().icon = readerIcons.forMessage(isRead = false)
        tap()
        assertEquals(3, calls.size)
        replace().setIcon(android.R.drawable.ic_popup_sync) // Unrelated animated glyph.
        tap()
        assertEquals(3, calls.size)
        replace("Delete")
        tap()
        assertEquals(3, calls.size)
        toolbar.menu.removeItem(id)
        tap()
        assertEquals(3, calls.size)
        fun newAnimation() = AnimationDrawable().apply {
            addFrame(ColorDrawable(android.graphics.Color.BLACK), 100)
            addFrame(ColorDrawable(android.graphics.Color.WHITE), 100)
        }
        val firstAnimation = newAnimation()
        val secondAnimation = newAnimation()
        assertTrue(firstAnimation.constantState == null || firstAnimation.constantState !== secondAnimation.constantState)
        replace().icon = firstAnimation
        drain()
        replace().icon = secondAnimation
        tap() // The fresh gesture cannot adopt an independently owned animation.
        assertEquals(3, calls.size)
    }

    @Test fun menuRefreshRetainsExpandedEditorQuerySelectionAndIdentity() {
        val (_, search) = search()
        search.setQuery("restored query", false)
        search.isIconified = false
        drain()
        val editor = descendants(toolbar).filterIsInstance<EditText>().first { it.isShown }
        editor.setSelection(4)
        editor.requestFocus()
        toolbar.menu.add(Menu.NONE, 99, Menu.NONE, "Other")
        drain()
        assertSame(editor, descendants(toolbar).filterIsInstance<EditText>().first { it.isShown })
        assertEquals("restored query", search.query.toString())
        assertEquals(4, editor.selectionStart)
        search.clearFocus()
        assertFalse(editor.hasFocus())
        drain()
        assertFalse(editor.hasFocus())
        assertTrue(search.requestFocus())
        assertTrue(editor.hasFocus())
        assertEquals(4, editor.selectionStart)
    }

    @Test fun iconifyingExpandedActionUsesOwnersCollapseCallbackExactlyOnce() {
        val (item, search) = search(collapse = true)
        var collapses = 0
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean { collapses++; return true }
        })
        assertTrue(item.expandActionView())
        drain()
        assertFalse(search.isIconified)
        search.isIconified = true
        drain()
        assertFalse(item.isActionViewExpanded)
        assertEquals(1, collapses)
    }

    @Test fun hidingExpandedItemRetainsItsPresentationUntilOwnersActualCollapse() {
        val (item, search) = search(collapse = true)
        var collapses = 0
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean { collapses++; return true }
        })
        assertTrue(item.expandActionView())
        drain()
        item.isVisible = false
        drain()
        assertTrue(item.isActionViewExpanded)
        assertFalse(search.isIconified)
        assertTrue(descendants(toolbar).filterIsInstance<EditText>().any { it.isShown })
        assertEquals(0, collapses)
        assertTrue(item.collapseActionView())
        drain()
        assertEquals(1, collapses)
        assertTrue((0 until toolbar.childCount).map(toolbar::getChildAt).any { it is LinearLayout && it.isShown })
    }

    @Test fun disabledExpandedSearchStillAllowsNativeBackAndHonorsCollapseVeto() {
        val (item, _) = search(collapse = true)
        var allowsCollapse = false
        var collapses = 0
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                collapses++
                return allowsCollapse
            }
        })
        assertTrue(item.expandActionView())
        item.isEnabled = false
        drain()
        val description = toolbar.collapseContentDescription ?: activity.getString(
            androidx.appcompat.R.string.abc_action_bar_up_description)
        val back = descendants(toolbar).filterIsInstance<NativeTopBarAction>()
            .first { action ->
                if (!action.isShown) false else {
                    // Native actions merge their semantic child's label into the node.
                    val node = action.accessibilityAction.createAccessibilityNodeInfo()
                    try { node?.contentDescription?.toString() == description.toString() }
                    finally { node?.recycle() }
                }
            }.accessibilityAction
        assertTrue(back.isEnabled)
        assertTrue(back.performClick())
        assertEquals(1, collapses)
        assertTrue(item.isActionViewExpanded)
        allowsCollapse = true
        assertTrue(back.performClick())
        drain()
        assertEquals(2, collapses)
        assertFalse(item.isActionViewExpanded)
    }

    @Test fun restoringQueryAndSubmittingFalseKeepsQueryAndCallsOwnerOnce() {
        val (_, search) = search()
        var submitted = ""
        var calls = 0
        search.setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            override fun onQueryTextChange(query: String) = false
            override fun onQueryTextSubmit(query: String): Boolean {
                submitted = query
                calls++
                return false
            }
        })
        search.setQuery("saved filter", false)
        search.isIconified = false
        drain()
        search.setQuery(search.query, true)
        assertEquals("saved filter", search.query.toString())
        assertEquals("saved filter", submitted)
        assertEquals(1, calls)
    }

    @Test fun headingRebindDoesNotRetireCallerOwnedSelector() {
        var closes = 0
        val selector = object : FrameLayout(activity), AutoCloseable {
            override fun close() { closes++ }
        }
        toolbar.setHeadingView(selector)
        val owner = selector.parent
        toolbar.setHeadingView(selector)
        assertSame(owner, selector.parent)
        toolbar.setHeadingView(null)
        assertNull(selector.parent)
        assertEquals(0, closes)
    }
}
