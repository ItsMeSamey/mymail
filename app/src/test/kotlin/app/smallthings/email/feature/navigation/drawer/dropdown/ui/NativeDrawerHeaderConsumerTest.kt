package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.android.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerHeaderConsumerTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private val first = account("First")
    private val second = account("Second")
    private val initial = DrawerContract.State(accounts = persistentListOf(first, second), selectedAccountId = first.id)

    @Test fun `drawer retains outgoing textured background until the account selector settles`() = withClock {
        withDrawer { drawer, _ ->
            fun activePane() = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list).parent as ViewGroup
            val old = activePane()
            val host = old.parent as ViewGroup
            val outgoing = old.background
            assertTrue(outgoing is smallthingz.ui.graphics.NoiseDrawable)
            assertTrue(drawer.background is smallthingz.ui.graphics.NoiseDrawable)
            drawer.render(initial.copy(showAccountSelection = true))
            val current = activePane()
            assertNotSame(old, current)
            assertSame(host, old.parent)
            assertSame(host, current.parent)
            assertSame(outgoing, old.background)
            assertTrue(current.background is smallthingz.ui.graphics.NoiseDrawable)
            assertNotSame(outgoing, current.background)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, old.importantForAccessibility)
            idle(2000)
            assertNull(old.parent)
            assertSame(current, activePane())
        }
    }

    @Test fun `narrow drawer with large type shows the account heading address and compact actions`() = withClock {
        val config = Configuration().apply { fontScale = 2f; screenWidthDp = 210 }
        withDrawer(width = 210, config = config) { drawer, _ ->
            val account = first.copy(name = "Long account heading for this mailbox", email = "synthetic@example.invalid")
            val state = initial.copy(accounts = persistentListOf(account))
            fun layout() {
                drawer.measure(View.MeasureSpec.makeMeasureSpec(210, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                drawer.layout(0, 0, 210, 800)
            }
            drawer.render(state)
            layout()
            val header = drawer.getChildAt(0)
            assertTrue("two title lines and an address must expand the header", header.height > 80)
            drawer.render(state.copy(showAccountSelection = true))
            layout()
            val list = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            val row = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView
            assertTrue("the list must allocate the account row's actual text height", row.height > 64)
            val pane = list.parent as ViewGroup
            val footer = pane.getChildAt(pane.childCount - 1) as ViewGroup
            assertEquals(3, footer.childCount)
            for (position in 0 until footer.childCount) {
                val target = footer.getChildAt(position) as ViewGroup
                val glyph = target.getChildAt(0)
                assertTrue(target.width >= 48 && target.height >= 48)
                assertTrue(glyph.left >= target.paddingLeft && glyph.right <= target.width - target.paddingRight)
                assertEquals((target.width - glyph.width) / 2, glyph.left)
            }
        }
    }

    @Test fun `actual account replacement animates and revokes retained avatar callbacks`() = withClock {
        withDrawer { drawer, events ->
            val body = body(drawer)
            val old = body.getChildAt(0) as ViewGroup
            val oldAvatar = old.getChildAt(0)
            oldAvatar.performClick()
            assertEquals(listOf(DrawerContract.Event.OnAccountViewClick(first)), events)
            events.clear()
            drawer.render(initial.copy(selectedAccountId = second.id))
            assertEquals(2, body.childCount)
            val next = body.getChildAt(1) as ViewGroup
            assertEquals(body.width.toFloat(), next.translationX, 0f)
            assertEquals(0f, next.alpha, 0f)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, old.importantForAccessibility)
            oldAvatar.performClick()
            assertTrue(events.isEmpty())
            next.getChildAt(0).performClick()
            assertEquals(listOf(DrawerContract.Event.OnAccountViewClick(second)), events)
            idle(80)
            assertTrue(next.translationX > 0f && next.translationX < body.width)
            assertTrue(next.alpha > 0f && next.alpha < 1f)
            idle(2000)
            assertNull(old.parent)
            assertSame(next, body.getChildAt(0))
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
        }
    }

    @Test fun `same account updates retain active pane motion and revoke replaced avatar`() = withClock {
        withDrawer { drawer, events ->
            val body = body(drawer)
            drawer.render(initial.copy(selectedAccountId = second.id))
            val active = body.getChildAt(1) as ViewGroup
            idle(64)
            val x = active.translationX
            val alpha = active.alpha
            assertTrue(x > 0f && x < body.width)
            val avatar = active.getChildAt(0)
            val updated = second.copy(unreadMessageCount = 7)
            drawer.render(initial.copy(accounts = persistentListOf(first, updated), selectedAccountId = second.id))
            assertSame(active, body.getChildAt(1))
            assertEquals(2, body.childCount)
            assertEquals(x, active.translationX, 0f)
            assertEquals(alpha, active.alpha, 0f)
            assertSame(avatar, active.getChildAt(0))
            avatar.performClick()
            assertEquals(listOf(DrawerContract.Event.OnAccountViewClick(updated)), events)
            events.clear()

            val renamed = updated.copy(name = "Renamed")
            drawer.render(initial.copy(accounts = persistentListOf(first, renamed), selectedAccountId = second.id))
            assertSame(active, body.getChildAt(1))
            assertNotSame(avatar, active.getChildAt(0))
            avatar.performClick()
            assertTrue(events.isEmpty())
            active.getChildAt(0).performClick()
            assertEquals(listOf(DrawerContract.Event.OnAccountViewClick(renamed)), events)
            idle(2000)
            assertEquals(1, body.childCount)
            assertSame(active, body.getChildAt(0))
            assertEquals(0f, active.translationX, 0f)
        }
    }

    @Test fun `selector title branch is immediate while retained chevron reverses smoothly`() = withClock {
        withDrawer { drawer, _ ->
            val body = body(drawer)
            val header = drawer.getChildAt(0) as ViewGroup
            val chevron = header.getChildAt(1)
            val original = body.getChildAt(0)
            drawer.render(initial.copy(showAccountSelection = true))
            assertEquals(1, body.childCount)
            assertNull(original.parent)
            val title = body.getChildAt(0) as ViewGroup
            assertEquals(1, title.childCount)
            assertEquals(0f, title.translationX, 0f)
            assertEquals(1f, title.alpha, 0f)
            assertSame(chevron, header.getChildAt(1))
            idle(48)
            val rotation = chevron.rotation
            assertTrue(rotation > 0f && rotation < 180f)
            drawer.render(initial)
            assertSame(chevron, header.getChildAt(1))
            assertEquals(rotation, chevron.rotation, 0.001f)
            assertEquals(1, body.childCount)
            assertNull(title.parent)
            assertEquals(2, (body.getChildAt(0) as ViewGroup).childCount)
            idle(2000)
            assertEquals(0f, chevron.rotation, 0f)
        }
    }

    @Test fun `actual drawer detach settles header and rejects current and retiring callbacks`() = withClock {
        withDrawer { drawer, events ->
            val body = body(drawer)
            val old = body.getChildAt(0) as ViewGroup
            val oldAvatar = old.getChildAt(0)
            drawer.render(initial.copy(selectedAccountId = second.id))
            val next = body.getChildAt(1) as ViewGroup
            val currentAvatar = next.getChildAt(0)
            idle(64)
            assertTrue(next.translationX > 0f)
            (drawer.parent as ViewGroup).removeView(drawer)
            assertEquals(1, body.childCount)
            assertNull(old.parent)
            assertEquals(0f, next.translationX, 0f)
            assertEquals(1f, next.alpha, 0f)
            oldAvatar.performClick()
            currentAvatar.performClick()
            assertTrue(events.isEmpty())
            idle(2000)
            assertSame(next, body.getChildAt(0))
            assertEquals(0f, next.translationX, 0f)
        }
    }

    @Test fun `actual drawer detach settles active header chevron to selected target`() = withClock {
        withDrawer { drawer, _ ->
            val chevron = (drawer.getChildAt(0) as ViewGroup).getChildAt(1)
            drawer.render(initial.copy(showAccountSelection = true))
            idle(48)
            assertTrue(chevron.rotation > 0f && chevron.rotation < 180f)
            (drawer.parent as ViewGroup).removeView(drawer)
            assertEquals(180f, chevron.rotation, 0f)
            idle(2000)
            assertEquals(180f, chevron.rotation, 0f)
        }
    }

    @Test fun `recycler rebuild preserves same folder chevron through rapid second toggle`() = withClock {
        withDrawer { drawer, _ ->
            val child = DisplayTreeFolder(
                displayFolder = UnifiedDisplayFolder(role = FolderRole.DRAFTS, unreadMessageCount = 0, starredMessageCount = 0),
                displayName = null, totalUnreadCount = 0, totalStarredCount = 0,
                children = persistentListOf(),
            )
            val parent = child.copy(
                displayFolder = UnifiedDisplayFolder(role = FolderRole.INBOX, unreadMessageCount = 0, starredMessageCount = 0),
                children = persistentListOf(child),
            )
            drawer.render(initial.copy(rootFolder = initial.rootFolder.copy(children = persistentListOf(parent))))
            fun layoutRows() {
                drawer.requestLayout()
                drawer.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                drawer.layout(0, 0, 320, 800)
            }
            layoutRows()
            val list = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            fun arrow(): View {
                val row = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView
                fun find(view: View): View? {
                    if (view is ImageView && (view.parent as? FrameLayout)?.isClickable == true) return view
                    if (view is ViewGroup) for (index in 0 until view.childCount) {
                        find(view.getChildAt(index))?.let { return it }
                    }
                    return null
                }
                return requireNotNull(find(row))
            }
            assertEquals(1, list.adapter!!.itemCount)
            val original = arrow()
            assertEquals(0f, original.rotation, 0f)
            assertTrue((original.parent as View).performClick())
            // A zero-height descendant has no adapter row until the native reveal starts.
            assertEquals(1, list.adapter!!.itemCount)
            layoutRows()
            val expanded = arrow()
            assertNotSame(original, expanded)
            idle(48)
            layoutRows()
            assertEquals(2, list.adapter!!.itemCount)
            val revealed = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView as NativeDrawerFolderRow
            assertTrue(revealed.height > 0 && revealed.height < revealed.content.height)
            val presented = expanded.rotation
            assertTrue(presented > 0f && presented < 180f)
            assertTrue((expanded.parent as View).performClick())
            // Collapsed content is removed immediately; the shrinking blank extent remains.
            assertEquals(2, list.adapter!!.itemCount)
            assertEquals(1, list.adapter!!.getItemViewType(1))
            layoutRows()
            val collapsed = arrow()
            assertNotSame(expanded, collapsed)
            assertEquals(presented, collapsed.rotation, 0.001f)
            idle(2000)
            layoutRows()
            assertEquals(0f, arrow().rotation, 0f)
            assertEquals(1, list.adapter!!.itemCount)
        }
    }

    @Test fun `Unified Inbox and the real account have distinct selected drawer actions`() {
        val unified = UnifiedDisplayAccount(unreadMessageCount = 0, starredMessageCount = 0, hasError = false)
        val accounts = persistentListOf(unified, first)
        val picker = initial.copy(accounts = accounts, selectedAccountId = unified.id, showAccountSelection = true)
        withDrawer(initialState = picker) { drawer, events ->
            val list = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            assertThat(list.adapter?.itemCount).isEqualTo(2)
            val titles = listOf(drawer.context.getString(DrawerApiR.string.integrated_inbox_title), first.name)
            accounts.forEachIndexed { index, account ->
                val item = requireNotNull(list.findViewHolderForAdapterPosition(index)).itemView as NativeDrawerFolderRow
                val row = item.content
                val label = row.descendants.filterIsInstance<TextView>().first { it.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                assertThat(label.createAccessibilityNodeInfo().text.toString()).isEqualTo(titles[index])
                assertThat(row.createAccessibilityNodeInfo().isSelected).isEqualTo(index == 0)
                row.performClick()
                assertThat(events.last()).isEqualTo(DrawerContract.Event.OnAccountClick(account))
            }
        }
    }

    private fun account(name: String) = MailDisplayAccount(
        id = AccountIdFactory.create(), name = name, email = "${name.lowercase()}@example.invalid",
        color = 0xff0060df.toInt(), hasAutoExpandFolder = false,
        unreadMessageCount = 0, starredMessageCount = 0, hasError = false,
    )

    private fun body(drawer: NativeDrawerView) = (drawer.getChildAt(0) as ViewGroup).getChildAt(0) as FrameLayout

    private fun withDrawer(
        width: Int = 320,
        config: Configuration? = null,
        initialState: DrawerContract.State = initial,
        block: (NativeDrawerView, MutableList<DrawerContract.Event>) -> Unit,
    ) {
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
            val events = mutableListOf<DrawerContract.Event>()
            val context = config?.let {
                ContextThemeWrapper(controller.get(), 0).apply { applyOverrideConfiguration(it) }
            } ?: controller.get()
            val drawer = NativeDrawerView(context, events::add)
            controller.get().setContentView(drawer, ViewGroup.LayoutParams(width, 800))
            assertTrue("Drawer must attach before focus dispatch", drawer.isAttachedToWindow)
            controller.windowFocusChanged(true)
            assertTrue("Drawer and ancestors must be shown", drawer.isShown)
            assertEquals("Drawer window must be visible", View.VISIBLE, drawer.windowVisibility)
            assertTrue("Drawer must have real window focus", drawer.hasWindowFocus())
            drawer.render(initialState)
            drawer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            drawer.layout(0, 0, width, 800)
            assertTrue(drawer.isAttachedToWindow && drawer.hasWindowFocus())
            assertTrue(body(drawer).width > 0)
            block(drawer, events)
        }
    }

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

    private fun withClock(block: () -> Unit) {
        val originalScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val application: android.app.Application = org.robolectric.RuntimeEnvironment.getApplication()
        val resolver = application.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val originalSetting = Settings.Global.getString(resolver, key)
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            Settings.Global.putFloat(resolver, key, 1f)
            setter.invoke(null, 1f)
            resolver.notifyChange(Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1f, readCachedAnimatorDurationScale(application), 0f)
            block()
        } finally {
            try {
                Settings.Global.putString(resolver, key, originalSetting)
                setter.invoke(null, originalScale)
                resolver.notifyChange(Settings.Global.getUriFor(key), null)
                shadowOf(Looper.getMainLooper()).idle()
            } finally {
                ShadowChoreographer.setFrameDelay(delay)
                ShadowChoreographer.setPaused(paused)
            }
        }
    }
}
