package app.smallthings.email.legacy.activity

import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.common.view.prepareReaderWebViewBackgroundTasks
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.messagelist.MessageListFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPool
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(application = ReaderTestApp::class)
class ReaderWarmupPaneTest : LegacyMailRobolectricTest() {
    // Borrow a real resumed window's lifecycle so the mailbox needn't open a database.
    class Home : MessageHomeActivity() {
        var windowLifecycle: Lifecycle? = null
        override val lifecycle: Lifecycle get() = windowLifecycle ?: super.lifecycle
        override val isDrawerEnabled = false
    }

    class NonReaderHost : BaseActivity() {
        fun enterCreate() = super.onCreate(null)
    }

    @Test fun homeRequestsBackgroundTasksBeforeBaseWindowSetup() {
        // Stop at the actual BaseActivity theme read, before a mailbox or account can be opened.
        val reachedWindowSetup = IllegalStateException("Reached base window setup")
        val theme: ThemeManager = mock()
        whenever(theme.appThemeResourceId).thenThrow(reachedWindowSetup)
        loadKoinModules(module {
            single<AppLanguageManager> { mock() }
            single<ThemeManager> { theme }
        })
        val facade = Class.forName("app.smallthings.email.core.android.common.view.WebViewExtensionsKt")
        var backgroundRequests = 0
        val observeRequest = org.mockito.stubbing.Answer<Any?> { invocation ->
            if (invocation.method.name == "prepareReaderWebViewBackgroundTasks") backgroundRequests++
            null
        }
        org.mockito.Mockito.mockStatic(facade, observeRequest).use { requests ->
            val other = Robolectric.buildActivity(NonReaderHost::class.java).get()
            assertSame(reachedWindowSetup, runCatching { other.enterCreate() }.exceptionOrNull())
            requests.verifyNoInteractions()

            for (savedState in listOf(null, Bundle())) {
                val home = Robolectric.buildActivity(Home::class.java).get()
                requests.verifyNoInteractions()
                assertSame(reachedWindowSetup, runCatching { home.onCreate(savedState) }.exceptionOrNull())
                assertEquals("Home must request background provider work before base window setup", 1, backgroundRequests)
                requests.verify { prepareReaderWebViewBackgroundTasks(home.applicationContext) }
                requests.verifyNoMoreInteractions()
                assertNull(ReflectionHelpers.getField<ReaderWebViewPool?>(home, "ownedReaderPool"))
                requests.clearInvocations()
                backgroundRequests = 0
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
        assertSame(warmed, pool.acquire(home).also { it.destroy() })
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
            acquired.destroy()
        }
    }

    @Test fun idleQueuedBeforeDownDefersConstructionThroughCancel() = fixture { home, pool ->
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
        dispatch(MotionEvent.ACTION_CANCEL)
        assertTrue(home.queueIfIdle())
        home.drainQueuedWarmup()
        assertNotNull(home.spare(pool))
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

    @Suppress("DEPRECATION")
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

    private fun fixture(check: (Home, ReaderWebViewPool) -> Unit) {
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
            val inbox = mock<MessageListFragment>()
            whenever(inbox.view).thenReturn(list)
            ReflectionHelpers.setField(home, "messageListFragment", inbox)
            ReflectionHelpers.setField(home, "drawnWarmupList", list)
            ReflectionHelpers.setField(home, "warmupResumed", true)
            // The async provider has already completed. Exercise the activity's queued SPARE stage.
            val state = MessageHomeActivity::class.java.getDeclaredField("readerWarmup").type
            ReflectionHelpers.setField(home, "readerWarmup", state.enumConstants!!.single { (it as Enum<*>).name == "SPARE" })
            val pool = home.readerWebViewPool
            try {
                check(home, pool)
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
    private fun Home.spare(pool: ReaderWebViewPool): View? = ReflectionHelpers.getField(pool, "spare")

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
