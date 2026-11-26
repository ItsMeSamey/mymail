package app.smallthings.email.legacy.activity

import android.os.Looper
import android.os.MessageQueue
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode
import app.smallthings.email.legacy.ui.R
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
import org.robolectric.util.ReflectionHelpers

class ReaderWarmupPaneTest : LegacyMailRobolectricTest() {
    // Borrow a real resumed window's lifecycle so the mailbox needn't open a database.
    class Home : MessageHomeActivity() {
        var windowLifecycle: Lifecycle? = null
        override val lifecycle: Lifecycle get() = windowLifecycle ?: super.lifecycle
        override val isDrawerEnabled = false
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

    private fun Home.drainQueuedWarmup() {
        val callback = ReflectionHelpers.getField<MessageQueue.IdleHandler>(this, "warmupIdle")
        // Run the actual idle callback at this precise point, after the route has changed.
        Looper.myQueue().removeIdleHandler(callback)
        assertFalse(callback.queueIdle())
    }
}
