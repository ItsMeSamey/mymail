package app.smallthings.email.legacy.activity

import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.descendants
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.mail.folder.FolderRole
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.messagelist.MessageListFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPool
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(application = ReaderTestApp::class)
class ReaderWarmupPaneTest : LegacyUiRobolectricTest() {
    // Borrow a real resumed window's lifecycle so the mailbox needn't open a database.
    class Home : MessageHomeActivity() {
        var windowLifecycle: Lifecycle? = null
        override val lifecycle: Lifecycle get() = windowLifecycle ?: super.lifecycle
        override val isDrawerEnabled = false
        fun stopHome() = super.onStop()
        fun resumeHome() = super.onPostResume()
    }

    class NonReaderHost : BaseActivity() {
        fun enterCreate() = super.onCreate(null)
    }

    @Test fun homeDoesNotStartABrowserBeforeBaseWindowSetup() {
        // Stop at the actual BaseActivity theme read, before a mailbox or account can be opened.
        val reachedWindowSetup = IllegalStateException("Reached base window setup")
        val theme: ThemeManager = mock()
        whenever(theme.appThemeResourceId).thenThrow(reachedWindowSetup)
        loadKoinModules(module {
            single<AppLanguageManager> { mock() }
            single<ThemeManager> { theme }
        })
        org.mockito.Mockito.mockStatic(androidx.webkit.WebViewCompat::class.java).use { requests ->
            val other = Robolectric.buildActivity(NonReaderHost::class.java).get()
            assertSame(reachedWindowSetup, runCatching { other.enterCreate() }.exceptionOrNull())
            requests.verifyNoInteractions()

            for (savedState in listOf(null, Bundle())) {
                val home = Robolectric.buildActivity(Home::class.java).get()
                requests.verifyNoInteractions()
                assertSame(reachedWindowSetup, runCatching { home.onCreate(savedState) }.exceptionOrNull())
                requests.verifyNoInteractions()
                requests.verifyNoMoreInteractions()
                assertNull(ReflectionHelpers.getField<ReaderBodyPool?>(home, "ownedReaderPool"))
                requests.clearInvocations()
            }
        }
    }

    @Test fun splitReaderAtIdleDefersConstructionUntilPlaceholder() = fixture { home, pool ->
        home.setMode(DisplayMode.SPLIT_VIEW)
        assertTrue(home.queueIfIdle())
        home.reader(MessageViewContainerFragment())
        home.drainQueuedWarmup()
        assertNull(home.spare(pool))
        assertFalse(home.queueIfIdle())

        // Opening a draft sets MESSAGE_LIST while leaving the split reader in place.
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertFalse(home.queueIfIdle())
        home.setMode(DisplayMode.SPLIT_VIEW)
        home.reader(null)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        val warmed = checkNotNull(home.spare(pool))
        assertSame(warmed, pool.acquire(home).also(pool::release))
    }

    @Test fun singlePaneListWarmsAndExistingSpareCanServeSplitReader() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        assertFalse(home.queueIfIdle())
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        val warmed = checkNotNull(home.spare(pool))
        home.setMode(DisplayMode.SPLIT_VIEW)
        home.reader(MessageViewContainerFragment())
        val acquired = pool.acquire(home)
        try {
            assertSame(warmed, acquired)
        } finally {
            pool.release(acquired)
        }
    }

    private fun Home.configureShellInbox(): ThemeManager {
        val theme = mock<ThemeManager>()
        whenever(theme.messageViewThemeResourceId).thenReturn(R.style.Theme2_Main_Light)
        loadKoinModules(module { single<ThemeManager> { theme } })
        ReflectionHelpers.setField(this, "search", LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX))
        val inbox = ReflectionHelpers.getField<MessageListFragment>(this, "messageListFragment")
        whenever(inbox.isSearchViewCollapsed()).thenReturn(true)
        return theme
    }

    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun firstSelectedReaderMayClaimOneUnboundIdleShell() = fixture { home, _ ->
        home.setMode(DisplayMode.MESSAGE_LIST)
        val theme = home.configureShellInbox()
        val events = mutableMapOf<String, Long>()
        ReaderOpenQaTrace.observeForQa { _, phase, _, _, time -> events[phase] = time }
        try {
            assertTrue(home.queueIfIdle())
            home.drainQueuedWarmup()
        } finally {
            ReaderOpenQaTrace.observeForQa(null)
        }
        val shell = checkNotNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
        val elapsedNs = events.getValue("idle-reader-shell-inflate-complete") - events.getValue("idle-reader-shell-inflate-start")
        println("Idle shell retained ${shell.descendants.count() + 1} views, host inflation ${elapsedNs / 1_000_000.0} ms")
        assertNull(shell.parent)
        assertFalse(shell.isAttachedToWindow)
        assertTrue(shell.layoutParams is android.widget.FrameLayout.LayoutParams)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, shell.layoutParams.width)
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, shell.layoutParams.height)
        assertEquals(View.GONE, shell.findViewById<View>(R.id.header_container).visibility)
        assertEquals(0, shell.findViewById<android.view.ViewGroup>(R.id.message_container).childCount)
        assertNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
    }

    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun foreignActivityCannotClaimTheInboxShell() = fixture { home, _ ->
        val theme = home.configureShellInbox()
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        val other = Robolectric.buildActivity(FragmentActivity::class.java).get()
        assertNull(home.takeIdleReaderShell(other, theme.messageViewThemeResourceId))
    }

    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun switchingToSplitViewDiscardsTheSinglePaneShell() = fixture { home, _ ->
        val theme = home.configureShellInbox()
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        home.setMode(DisplayMode.SPLIT_VIEW)
        assertNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
    }

    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aResizedWindowCannotClaimTheOriginalViewportShell() = fixture { home, _ ->
        val theme = home.configureShellInbox()
        home.setMode(DisplayMode.MESSAGE_LIST)
        val root = ReflectionHelpers.getField<RecyclerView>(home, "drawnWarmupList").rootView
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        root.layout(0, 0, root.width + 100, root.height)
        assertNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
    }

    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun idleQueuedBeforeDownDefersConstructionThroughCancel() = fixture { home, pool ->
        val theme = home.configureShellInbox()
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        home.window.decorView // Install the real PhoneWindow dispatch target in this unstarted host.
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1f, 1f, 0)
            try { home.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN)
        home.drainQueuedWarmup()
        assertNull(home.spare(pool))
        assertFalse(home.queueIfIdle())
        assertNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
        dispatch(MotionEvent.ACTION_CANCEL)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        assertNotNull(home.spare(pool))
        assertNotNull(home.takeIdleReaderShell(home, theme.messageViewThemeResourceId))
    }

    @Test fun returningListDefersConstructionUntilRouteMotionFinishes() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        val list = ReflectionHelpers.getField<RecyclerView>(home, "drawnWarmupList")
        val motion = ReflectionHelpers.getField<NativeRouteMotion>(home, "routeMotion")
        motion.enter(list, forward = false, layoutDirection = list.layoutDirection)
        try {
            assertTrue(motion.isRunning)
            home.drainQueuedWarmup()
            assertNull(home.spare(pool))
        } finally {
            motion.finish()
        }
        assertTrue(home.queueIfIdle())
    }

    @Test fun stoppingHomeDropsOnlyTheIdleRendererAndAllowsTheForegroundListToWarmAgain() =
        lifecycleFixture { home, pool, controller ->
            val selected = pool.acquire(home)
            pool.warmForSwipe()
            val spare = checkNotNull(home.spare(pool))
            assertNotSame(selected, spare)
            controller.pause()
            assertSame(spare, home.spare(pool))
            controller.stop()
            home.stopHome()
            assertFalse(pool.hasReady)
            assertNull(home.spare(pool))
            val late = pool.acquire(home)
            pool.release(late)
            pool.warm()
            assertNull(home.spare(pool))
            controller.restart().start().resume().windowFocusChanged(true)
            home.resumeHome()
            assertTrue(home.preDrawQueuesWarmup())
            home.drainQueuedWarmup()
            val next = checkNotNull(home.spare(pool))
            assertNotSame(spare, next)
            assertSame(next, pool.acquire(home))
            pool.release(next)
            pool.release(selected)
        }

    @Test fun stoppingHomeRetiresAnAlreadyReturnedSpareAndRejectsADuplicateReturn() =
        lifecycleFixture { home, pool, controller ->
            val renderer = pool.acquire(home)
            pool.release(renderer)
            assertSame(renderer, home.spare(pool))
            controller.pause().stop()
            home.stopHome()
            pool.release(renderer)
            assertNull(home.spare(pool))
            assertFalse(pool.hasReady)
        }

    @Test fun aLateSelectedBindCannotRepopulateATrimmedStoppedHome() =
        lifecycleFixture { home, pool, controller ->
            controller.pause().stop()
            home.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            val late = pool.acquire(home)
            late.displayHtmlContent("<p>Late</p>", true, null, null) {}
            pool.release(late)
            assertNull(ReflectionHelpers.getField<Any?>(late, "message"))
            assertNull(home.spare(pool))
        }

    @Test fun stoppingSelectedReaderKeepsItsOneShotSwipeSpareForTheReturn() =
        lifecycleFixture { home, pool, controller ->
            home.setMode(DisplayMode.MESSAGE_VIEW)
            val selected = pool.acquire(home)
            val reader = home.mockSwipeReader()
            home.requestReaderSwipeSpare(reader)
            assertTrue(home.queueIfIdle())
            home.drainQueuedWarmup()
            val spare = checkNotNull(home.spare(pool))
            controller.pause().stop()
            home.stopHome()
            assertTrue(pool.hasReady)
            controller.restart().start().resume()
            assertSame(spare, pool.acquireReady(home))
            pool.release(spare)
            pool.release(selected)
        }

    @Test fun retainedSplitReaderObeysMemoryPressureWhileHomeIsStopped() =
        lifecycleFixture { home, pool, controller ->
            home.setMode(DisplayMode.SPLIT_VIEW)
            home.mockSwipeReader()
            val selected = pool.acquire(home)
            pool.warm()
            val spare = checkNotNull(home.spare(pool))
            controller.pause().stop()
            home.stopHome()
            assertSame(spare, home.spare(pool))
            home.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(home.spare(pool))
            pool.release(selected)
            assertNull(home.spare(pool))
        }

    @Test fun systemUiHiddenKeepsTheSelectedDocumentAndRetiresOnlyItsSpare() =
        lifecycleFixture { home, pool, controller ->
            home.setMode(DisplayMode.MESSAGE_VIEW)
            home.mockSwipeReader()
            val window = controller.get()
            val page = android.widget.FrameLayout(window)
            val selected = pool.acquire(home)
            page.addView(selected)
            selected.displayHtmlContent("<p>Local lifecycle fixture</p>", true, null, null) {}
            val request = checkNotNull(ReflectionHelpers.getField<Any?>(selected, "message"))
            pool.warm()
            assertTrue(pool.hasReady)
            home.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(home.spare(pool))
            assertSame(page, selected.parent)
            assertSame(request, ReflectionHelpers.getField<Any?>(selected, "message"))
            page.removeView(selected)
            pool.release(selected)
        }

    @Test fun stoppingForConfigurationRecreationDropsTheOldReaderSpare() =
        lifecycleFixture { home, pool, controller ->
            home.setMode(DisplayMode.MESSAGE_VIEW)
            home.mockSwipeReader()
            pool.warm()
            assertTrue(pool.hasReady)
            ReflectionHelpers.setField(home, "mChangingConfigurations", true)
            controller.pause().stop()
            home.stopHome()
            assertNull(home.spare(pool))
        }

    @Test fun lowMemoryCancelsQueuedSpareWhileInboxIsStillVisible() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_LIST)
        assertTrue(home.queueIfIdle())
        home.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(home.queueIfIdle())
        // Even an idle callback already obtained by the queue cannot construct after retirement.
        home.drainQueuedWarmup()
        assertNull(home.spare(pool))
    }

    @Test fun selectedBodyCanProvisionOneSpareOnlyOnSubsequentIdle() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        val selected = pool.acquire(home)
        val reader = home.mockSwipeReader()
        try {
            home.requestReaderSwipeSpare(reader)
            assertNull(home.spare(pool))
            assertTrue(home.queueIfIdle())
            home.drainQueuedWarmup()
            val prepared = checkNotNull(home.spare(pool))
            val speculative = checkNotNull(pool.acquireReady(home))
            assertSame(prepared, speculative)
            home.requestReaderSwipeSpare(reader)
            assertFalse(home.queueIfIdle())
            pool.release(speculative)
        } finally {
            pool.release(selected)
        }
    }

    @Test fun alreadyReadySpareOffersUntouchedReaderAPreviewWithoutConstruction() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        val selected = pool.acquire(home)
        val reader = home.mockSwipeReader()
        try {
            pool.warmForSwipe()
            val existing = checkNotNull(home.spare(pool))
            home.requestReaderSwipeSpare(reader)
            assertSame(existing, home.spare(pool))
            val calls = org.mockito.Mockito.mockingDetails(reader).invocations
            assertTrue("A ready spare must offer the selected owner a preview idle",
                calls.any { it.method.name.substringBefore('$') == "requestIdleNextPreview" })
        } finally {
            pool.release(selected)
        }
    }

    @Test fun idleWithPendingReaderLayoutWaitsForTheNextDraw() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        val selected = pool.acquire(home)
        val reader = home.mockSwipeReader()
        val root = checkNotNull(reader.view)
        try {
            home.requestReaderSwipeSpare(reader)
            assertTrue(home.queueIfIdle())
            root.requestLayout()
            assertTrue(root.isLayoutRequested)
            home.drainQueuedWarmup()
            assertNull(home.spare(pool))
            assertFalse(home.queueIfIdle())

            val spec = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
            root.measure(spec, spec)
            root.layout(0, 0, 320, 320)
            assertFalse(root.isLayoutRequested)
            assertTrue(home.preDrawQueuesWarmup())
            home.drainQueuedWarmup()
            assertNotNull(home.spare(pool))
        } finally {
            pool.release(selected)
        }
    }

    @Test fun onlySelectedReaderScrollRetiresTheSwipeSpareOpportunity() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        val selected = pool.acquire(home)
        val reader = home.mockSwipeReader()
        val scroll = View(checkNotNull(reader.view).context)
        whenever(reader.readerSwipeScroll).thenReturn(scroll)
        try {
            home.requestReaderSwipeSpare(reader)
            assertTrue(home.queueIfIdle())
            home.notifyTreeScroll()
            assertTrue(home.queueIfIdle())
            assertNull(home.spare(pool))

            scroll.scrollTo(0, 1)
            home.notifyTreeScroll()
            home.drainQueuedWarmup()
            scroll.scrollTo(0, 0)
            home.requestReaderSwipeSpare(reader)
            assertFalse(home.queueIfIdle())
            assertNull(home.spare(pool))
        } finally {
            pool.release(selected)
        }
    }


    @Test fun inputAndLossOfNeighborEligibilityRevokeAnAlreadyQueuedReaderSpare() = fixture { home, pool ->
        home.setMode(DisplayMode.MESSAGE_VIEW)
        val selected = pool.acquire(home)
        val reader = home.mockSwipeReader()
        try {
            home.requestReaderSwipeSpare(reader)
            assertTrue(home.queueIfIdle())
            whenever(reader.needsSwipeRenderer()).thenReturn(false)
            home.drainQueuedWarmup()
            assertNull(home.spare(pool))
            whenever(reader.needsSwipeRenderer()).thenReturn(true)
            home.requestReaderSwipeSpare(reader)
            assertTrue(home.queueIfIdle())
            home.onUserInteraction()
            home.drainQueuedWarmup()
            home.requestReaderSwipeSpare(reader)
            assertFalse(home.queueIfIdle())
            assertNull(home.spare(pool))
        } finally {
            pool.release(selected)
        }
    }

    private fun Home.mockSwipeReader(): MessageViewContainerFragment {
        val inbox = ReflectionHelpers.getField<MessageListFragment>(this, "messageListFragment")
        val root = checkNotNull(inbox.view)
        return mock<MessageViewContainerFragment>().also {
            whenever(it.view).thenReturn(root)
            whenever(it.needsSwipeRenderer()).thenReturn(true)
            reader(it)
        }
    }

    private fun fixture(check: (Home, ReaderBodyPool) -> Unit) =
        lifecycleFixture { home, pool, _ -> check(home, pool) }

    private fun lifecycleFixture(
        check: (Home, ReaderBodyPool, org.robolectric.android.controller.ActivityController<FragmentActivity>) -> Unit,
    ) {
        loadKoinModules(module { single<AppLanguageManager> { mock() } })
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            val owner = controller.get()
            val list = RecyclerView(owner).apply {
                id = R.id.message_list
                layoutManager = LinearLayoutManager(owner)
                itemAnimator = null
            }
            owner.setContentView(list)
            shadowOf(Looper.getMainLooper()).idle()
            controller.windowFocusChanged(true)
            val spec = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
            list.measure(spec, spec)
            list.layout(0, 0, 320, 320)
            assertTrue(list.isShown && list.hasWindowFocus() && list.isLaidOut && !list.isLayoutRequested)

            val home = Robolectric.buildActivity(Home::class.java).get()
            home.setTheme(R.style.Theme_Legacy_Test)
            home.windowLifecycle = owner.lifecycle
            // The split fixture sends Home's real support lifecycle callbacks into the initialized window manager.
            ReflectionHelpers.setField(home, "mFragments",
                ReflectionHelpers.getField<androidx.fragment.app.FragmentController>(owner, "mFragments"))
            val inbox = mock<MessageListFragment>()
            whenever(inbox.view).thenReturn(list)
            ReflectionHelpers.setField(home, "messageListFragment", inbox)
            ReflectionHelpers.setField(home, "drawnWarmupList", list)
            ReflectionHelpers.setField(home, "warmupResumed", true)
            // Exercise the activity's pending native warmup after its list has drawn.
            val state = MessageHomeActivity::class.java.getDeclaredField("readerWarmup").type
            ReflectionHelpers.setField(home, "readerWarmup", state.enumConstants!!.single { (it as Enum<*>).name == "PENDING" })
            val pool = home.readerBodyPool
            try {
                check(home, pool, controller)
            } finally {
                ReflectionHelpers.callInstanceMethod<Unit>(home, "stopObservingReaderWarmup")
                pool.close()
            }
        }
    }

    private fun Home.setMode(mode: DisplayMode) = ReflectionHelpers.setField(this, "displayMode", mode)
    private fun Home.reader(fragment: MessageViewContainerFragment?) {
        ReflectionHelpers.setField(this, "messageViewContainerFragment", fragment)
    }
    private fun Home.spare(pool: ReaderBodyPool): NativeMessageBodyView? = ReflectionHelpers.getField(pool, "spare")

    private fun Home.queueIfIdle(): Boolean {
        ReflectionHelpers.callInstanceMethod<Unit>(this, "queueReaderWarmupIfIdle")
        return ReflectionHelpers.getField(this, "warmupIdleQueued")
    }

    private fun Home.preDrawQueuesWarmup(): Boolean {
        ReflectionHelpers.getField<ViewTreeObserver.OnPreDrawListener>(this, "warmupPreDraw").onPreDraw()
        return ReflectionHelpers.getField(this, "warmupIdleQueued")
    }

    private fun Home.notifyTreeScroll() {
        ReflectionHelpers.getField<ViewTreeObserver.OnScrollChangedListener>(this, "swipeScrollChanged").onScrollChanged()
    }

    private fun Home.drainQueuedWarmup() {
        val callback = ReflectionHelpers.getField<MessageQueue.IdleHandler>(this, "warmupIdle")
        // Run the actual idle callback at this precise point, after the route has changed.
        Looper.myQueue().removeIdleHandler(callback)
        assertFalse(callback.queueIdle())
    }
}
