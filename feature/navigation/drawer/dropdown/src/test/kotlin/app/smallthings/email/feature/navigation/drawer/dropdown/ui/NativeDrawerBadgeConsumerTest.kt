package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.api.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import java.time.Duration
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeText
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerBadgeConsumerTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private val first = account("First", 7)
    private val initial = DrawerContract.State(
        accounts = persistentListOf(first), selectedAccountId = first.id, showAccountSelection = true,
    )

    @Test fun `same account count updates retain badge host and current fade pose`() = withDrawer { rig ->
        val host = rig.badge()
        val counts = host.getChildAt(0)
        rig.render(first.copy(unreadMessageCount = 11))
        assertSame(host, rig.badge())
        assertSame(counts, host.getChildAt(0))
        assertEquals(1, host.childCount)
        assertEquals(1f, counts.alpha, 0f)
        assertTrue(texts(counts).contains("11"))

        rig.render(rig.account.copy(hasError = true))
        assertEquals(2, host.childCount)
        val warning = (0 until host.childCount).map(host::getChildAt).single { it !== counts }
        idle(64)
        val countAlpha = counts.alpha
        val warningAlpha = warning.alpha
        assertTrue(countAlpha > 0f && countAlpha < 1f)
        assertTrue(warningAlpha > 0f && warningAlpha < 1f)
        rig.render(rig.account.copy(unreadMessageCount = 22))
        assertSame(host, rig.badge())
        assertEquals(2, host.childCount)
        assertEquals(countAlpha, counts.alpha, 0f)
        assertEquals(warningAlpha, warning.alpha, 0f)
        assertTrue(texts(counts).contains("22"))
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, counts.importantForAccessibility)
        rig.row().performClick()
        assertEquals(listOf(DrawerContract.Event.OnAccountClick(rig.account)), rig.events)
    }

    @Test fun `rapid badge reversal preserves both scenes and native decoration bubbles row taps`() = withDrawer { rig ->
        val host = rig.badge()
        val counts = host.getChildAt(0)
        rig.render(first.copy(hasError = true))
        idle(64)
        val warning = (0 until host.childCount).map(host::getChildAt).single { it !== counts }
        val countAlpha = counts.alpha
        val warningAlpha = warning.alpha
        assertTrue(countAlpha > 0f && countAlpha < 1f)
        rig.render(rig.account.copy(hasError = false))
        assertSame(host, rig.badge())
        assertEquals(2, host.childCount)
        assertEquals(countAlpha, counts.alpha, 0f)
        assertEquals(warningAlpha, warning.alpha, 0f)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, warning.importantForAccessibility)
        tapBadge(rig)
        assertEquals(listOf(DrawerContract.Event.OnAccountClick(rig.account)), rig.events)
        idle(2000)
        assertEquals(1, host.childCount)
        assertSame(counts, host.getChildAt(0))
        assertEquals(1f, counts.alpha, 0f)
        assertNull(warning.parent)
    }

    @Test fun `legacy visibility config cannot hide starred counts`() = withDrawer { rig ->
        val next = first.copy(starredMessageCount = 13)
        rig.render(next, showStarredCount = false)
        val host = rig.badge()
        assertTrue(texts(host).contains("13"))

        rig.render(next, showStarredCount = true)
        assertSame(host, rig.badge())
        assertTrue(texts(host).contains("13"))
        val selectedInk = rig.drawer.context.nativeColorScheme().onSecondaryContainer
        val counts = host.descendants.filterIsInstance<NativeText>().toList()
        assertEquals(setOf("7", "13"), counts.map { it.text.toString() }.toSet())
        assertTrue(counts.all { it.currentTextColor == selectedInk })
        assertEquals(selectedInk, host.descendants.filterIsInstance<ImageView>().single().imageTintList!!.defaultColor)
        assertTrue(rig.row().createAccessibilityNodeInfo().isSelected)

        rig.render(next, showStarredCount = false)
        assertSame(host, rig.badge())
        assertTrue(texts(host).contains("13"))
    }

    @Test fun `starred badge tracks active account counts and removes zero counts`() = withDrawer { rig ->
        val next = first.copy(starredMessageCount = 2)
        rig.render(next, showStarredCount = true)
        assertEquals(listOf("2", "7"), texts(rig.badge()))
        rig.render(next.copy(starredMessageCount = 1), showStarredCount = true)
        assertEquals(listOf("1", "7"), texts(rig.badge()))
        rig.render(next.copy(starredMessageCount = 0), showStarredCount = true)
        assertEquals(listOf("7"), texts(rig.badge()))
        assertFalse(rig.badge().descendants.any { it is ImageView })

        val second = account("Second", 0).copy(starredMessageCount = 3)
        rig.render(second, showStarredCount = true)
        assertEquals(listOf("3"), texts(rig.badge()))
        rig.render(second.copy(starredMessageCount = 0))
        assertTrue(texts(rig.badge()).isEmpty())
        assertFalse(rig.badge().descendants.any { it is ImageView })
    }

    @Test fun `different account cannot inherit old badge visuals or old row action`() = withDrawer { rig ->
        rig.render(first.copy(hasError = true))
        idle(64)
        val oldRow = rig.row()
        val oldHost = rig.badge()
        val oldViewport = requireNotNull(rig.list.findViewHolderForAdapterPosition(0)).itemView
        pointer(oldViewport, MotionEvent.ACTION_DOWN)
        val second = account("Second", 42)
        rig.render(second)
        pointer(oldViewport, MotionEvent.ACTION_UP)
        idle(0)
        assertTrue(rig.events.isEmpty())
        val current = rig.badge()
        assertEquals(1, current.childCount)
        assertEquals(1f, current.getChildAt(0).alpha, 0f)
        assertTrue(texts(current).contains("42"))
        assertFalse(texts(current).contains("7"))
        oldRow.performClick()
        assertTrue(rig.events.all { it == DrawerContract.Event.OnAccountClick(second) })
        rig.events.clear()
        rig.row().performClick()
        assertEquals(listOf(DrawerContract.Event.OnAccountClick(second)), rig.events)
        if (oldHost !== current) assertFalse(oldHost.isShown)
        idle(1000)
        assertEquals(listOf(DrawerContract.Event.OnAccountClick(second)), rig.events)
        assertEquals(1, current.childCount)
        assertTrue(texts(current).contains("42"))
    }

    @Test fun `lifecycle stop and local drawer hiding settle retained badge scenes`() = withDrawer { rig ->
        rig.render(first.copy(hasError = true))
        idle(64)
        assertEquals(2, rig.badge().childCount)
        rig.owner.lifecycle.currentState = Lifecycle.State.CREATED
        assertSettled(rig.badge())
        rig.owner.lifecycle.currentState = Lifecycle.State.RESUMED
        rig.render(rig.account.copy(hasError = false))
        idle(64)
        assertEquals(2, rig.badge().childCount)
        rig.drawer.visibility = View.GONE
        assertSettled(rig.badge())
        idle(1000)
        assertSettled(rig.badge())
        rig.drawer.visibility = View.VISIBLE
        rig.layout()
        rig.render(rig.account.copy(hasError = true))
        idle(64)
        assertEquals(2, rig.badge().childCount)
    }

    @Test fun `detached retained drawer settles and reattachment uses renewed native scope`() = withDrawer { rig ->
        rig.render(first.copy(hasError = true))
        idle(64)
        assertEquals(2, rig.badge().childCount)
        val host = rig.badge()
        rig.parent.removeView(rig.drawer)
        assertSettled(host)
        rig.parent.addView(rig.drawer, ViewGroup.LayoutParams(320, 800))
        rig.layout()
        assertTrue(rig.drawer.isAttachedToWindow && rig.drawer.hasWindowFocus())
        rig.render(rig.account.copy(hasError = false))
        idle(64)
        assertEquals(2, rig.badge().childCount)
        assertTrue((0 until rig.badge().childCount).all {
            rig.badge().getChildAt(it).alpha > 0f && rig.badge().getChildAt(it).alpha < 1f
        })
        idle(2000)
        assertSettled(rig.badge())
    }

    @Test fun `zero system duration scale switches account badge immediately`() = withDrawer(scale = 0f) { rig ->
        val host = rig.badge()
        rig.render(first.copy(hasError = true))
        assertSame(host, rig.badge())
        assertSettled(host)
        rig.render(rig.account.copy(hasError = false, unreadMessageCount = 33))
        assertSettled(host)
        assertTrue(texts(host).contains("33"))
        idle(1000)
        assertSettled(host)
    }

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private inner class Rig(
        val drawer: NativeDrawerView,
        val events: MutableList<DrawerContract.Event>,
        val owner: Owner,
        val parent: ViewGroup,
    ) {
        var account = first
            private set
        val list: RecyclerView get() = drawer.findViewById(DrawerApiR.id.navigation_drawer_native_list)
        fun row(): LinearLayout =
            (requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView as NativeDrawerFolderRow).content
        fun badge(): FrameLayout = row().let { it.getChildAt(it.childCount - 1) as FrameLayout }
        fun render(next: MailDisplayAccount, showStarredCount: Boolean = false) {
            account = next
            drawer.render(initial.copy(
                accounts = persistentListOf(next),
                selectedAccountId = next.id,
                config = initial.config.copy(showStarredCount = showStarredCount),
            ))
            layout()
        }
        fun layout() {
            // Complete posted RecyclerView rebind work without advancing the animation clock.
            repeat(2) {
                drawer.requestLayout()
                drawer.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                drawer.layout(0, 0, 320, 800)
                idle(0)
            }
        }
    }

    private fun withDrawer(scale: Float = 1f, block: (Rig) -> Unit) = withClock(scale) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            // Complete ordinary window startup while there are no native motion actors.
            val bootstrapPaused = ShadowChoreographer.isPaused()
            try {
                ShadowChoreographer.setPaused(false)
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(bootstrapPaused)
            }
            val decor = controller.get().window.decorView
            assertTrue("Activity window must attach", decor.isAttachedToWindow)
            assertTrue("Activity window must be shown", decor.isShown)
            assertEquals("Activity window must be visible", View.VISIBLE, decor.windowVisibility)
            assertTrue("Activity window must have real focus", decor.hasWindowFocus())
            val owner = Owner()
            val events = mutableListOf<DrawerContract.Event>()
            val drawer = NativeDrawerView(controller.get(), events::add)
            drawer.setViewTreeLifecycleOwner(owner)
            controller.get().setContentView(drawer, ViewGroup.LayoutParams(320, 800))
            assertTrue("Drawer must attach before focus dispatch", drawer.isAttachedToWindow)
            controller.windowFocusChanged(true)
            assertTrue("Drawer and ancestors must be shown", drawer.isShown)
            assertEquals("Drawer window must be visible", View.VISIBLE, drawer.windowVisibility)
            assertTrue("Drawer must have real window focus", drawer.hasWindowFocus())
            drawer.render(initial)
            val rig = Rig(drawer, events, owner, drawer.parent as ViewGroup)
            try {
                idle(0)
                rig.layout()
                assertTrue(drawer.isAttachedToWindow && drawer.hasWindowFocus() && drawer.isShown)
                assertTrue(rig.badge().width > 0)
                block(rig)
            } finally {
                (drawer.parent as? ViewGroup)?.removeView(drawer)
                owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                idle(0)
            }
        }
    }

    private fun tapBadge(rig: Rig) {
        val viewport = requireNotNull(rig.list.findViewHolderForAdapterPosition(0)).itemView as ViewGroup
        val badge = rig.badge()
        val bounds = Rect(0, 0, badge.width, badge.height)
        viewport.offsetDescendantRectToMyCoords(badge, bounds)
        assertTrue(bounds.width() > 0 && bounds.height() > 0)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                assertTrue("Badge gesture must be handled by the row", viewport.dispatchTouchEvent(event))
            } finally { event.recycle() }
        }
        // ACTION_UP posts PerformClick behind the layout requested by the rebind.
        idle(16)
    }

    private fun pointer(view: View, action: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, view.width / 2f, view.height / 2f, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun assertSettled(host: FrameLayout) {
        assertEquals(1, host.childCount)
        assertEquals(1f, host.getChildAt(0).alpha, 0f)
    }

    private fun texts(view: View): List<String> = buildList {
        if (view is NativeText) add(view.text.toString())
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(texts(view.getChildAt(index)))
    }

    private fun account(name: String, unread: Int) = MailDisplayAccount(
        id = AccountIdFactory.create(), name = name, email = name.lowercase() + "@example.invalid",
        color = 0xff0060df.toInt(), hasAutoExpandFolder = false,
        unreadMessageCount = unread, starredMessageCount = 0, hasError = false,
    )

    private fun idle(millis: Long) {
        require(millis >= 0)
        val before = android.os.SystemClock.uptimeMillis()
        val looper = shadowOf(Looper.getMainLooper())
        var remaining = millis
        if (remaining == 0L) looper.idleFor(Duration.ZERO)
        // Paused vsync needs each frame opportunity, not one jump to the final timestamp.
        while (remaining > 0) {
            val step = minOf(16L, remaining)
            looper.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("Frame stepping must preserve requested elapsed time",
            millis, android.os.SystemClock.uptimeMillis() - before)
    }

    private fun withClock(scale: Float, block: () -> Unit) {
        val context = RuntimeEnvironment.getApplication()
        val resolver = context.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val previousSetting = Settings.Global.getString(resolver, key)
        val previousScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            Settings.Global.putFloat(resolver, key, scale)
            setter.invoke(null, scale)
            resolver.notifyChange(Settings.Global.getUriFor(key), null)
            idle(0)
            assertEquals(scale, readCachedAnimatorDurationScale(context), 0f)
            block()
        } finally {
            try {
                Settings.Global.putString(resolver, key, previousSetting)
            } finally {
                try {
                    setter.invoke(null, previousScale)
                } finally {
                    try {
                        resolver.notifyChange(Settings.Global.getUriFor(key), null)
                        idle(0)
                    } finally {
                        try { ShadowChoreographer.setFrameDelay(delay) }
                        finally { ShadowChoreographer.setPaused(paused) }
                    }
                }
            }
        }
    }
}
