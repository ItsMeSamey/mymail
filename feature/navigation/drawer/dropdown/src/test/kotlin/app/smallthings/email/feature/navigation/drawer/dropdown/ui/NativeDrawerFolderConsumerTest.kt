package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.Parcelable
import android.provider.Settings
import android.util.SparseArray
import android.view.MotionEvent
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.navigation.drawer.api.R as DrawerApiR
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayTreeFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeDrawerFolderConsumerTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    private val account = MailDisplayAccount(
        id = AccountIdFactory.create(), name = "Synthetic", email = "synthetic@example.invalid",
        color = 0xff0060df.toInt(), hasAutoExpandFolder = false,
        unreadMessageCount = 0, starredMessageCount = 0, hasError = false,
    )
    private val initial = DrawerContract.State(accounts = persistentListOf(account), selectedAccountId = account.id)

    @Test fun `manage folders targets the displayed mailbox and is absent from picker and unified panes`() {
        withDrawer(listOf(tree("root")), scale = 0f) { f ->
            val other = account.copy(id = AccountIdFactory.create())
            val unified = UnifiedDisplayAccount(0, 0, false)
            val state = f.state.copy(accounts = persistentListOf(account, other, unified))
            val label = f.drawer.context.getString(
                app.smallthings.email.feature.navigation.drawer.dropdown.R.string.navigation_drawer_dropdown_action_manage_folders,
            )
            fun button() = f.drawer.descendants.singleOrNull { it.contentDescription == label }
            f.drawer.render(state)
            val first = requireNotNull(button())
            first.performClick()
            assertEquals(DrawerContract.Event.OnManageFoldersClick(account.id), f.events.single())
            f.drawer.render(state.copy(selectedAccountId = other.id))
            first.performClick()
            requireNotNull(button()).performClick()
            assertEquals(listOf(DrawerContract.Event.OnManageFoldersClick(account.id),
                DrawerContract.Event.OnManageFoldersClick(other.id)), f.events)
            f.drawer.render(state.copy(showAccountSelection = true))
            assertNull(button())
            f.drawer.render(state.copy(selectedAccountId = unified.id))
            assertNull(button())
        }
    }

    @Test fun `two arrow clicks before layout resolve current logical toggle`() {
        withDrawer(listOf(tree("root", listOf(tree("child"))))) { f ->
            val button = arrow(f.list, 0).parent as View
            button.performClick()
            assertEquals(1, f.list.adapter!!.itemCount)
            button.performClick()
            idle(2500)
            layout(f.drawer)
            assertEquals(1, f.list.adapter!!.itemCount)
            assertEquals(0f, arrow(f.list, 0).rotation, 0f)
        }
    }

    @Test fun `zero scale keeps immediate final rows and chevrons`() {
        withDrawer(listOf(tree("root", listOf(tree("child")))), scale = 0f) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            assertEquals(2, f.list.adapter!!.itemCount)
            layout(f.drawer)
            assertEquals(180f, arrow(f.list, 0).rotation, 0f)
            (arrow(f.list, 0).parent as View).performClick()
            assertEquals(1, f.list.adapter!!.itemCount)
            layout(f.drawer)
            assertEquals(0f, arrow(f.list, 0).rotation, 0f)
        }
    }

    @Test fun `partial row admits visible action pixels but not an unrevealed expand control`() {
        val child = tree("child", listOf(tree("grandchild")))
        withDrawer(listOf(tree("root", listOf(child)))) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(64)
            layout(f.drawer)
            val partial = holder(f.list, 1)
            assertTrue(partial.height > 0 && partial.height < partial.content.height)
            // Exercise an exact one-pixel clipping boundary without advancing the animation clock.
            partial.geometry(1, partial.content.height, true)
            layout(f.drawer)
            partial.content.performClick()
            assertEquals(listOf(DrawerContract.Event.OnFolderClick(child.displayFolder!!)), f.events)
            f.events.clear()
            val hiddenExpand = arrow(f.list, 1).parent as View
            assertNull(partial.actionClip(hiddenExpand))
            hiddenExpand.performClick()
            assertFalse(hiddenExpand.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, Bundle()))
            val node = partial.content.createAccessibilityNodeInfo()
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            assertEquals(1, bounds.height())
            idle(2500)
            layout(f.drawer)
            assertEquals(2, f.list.adapter!!.itemCount)
            assertEquals(0f, arrow(f.list, 1).rotation, 0f)
            assertTrue(f.events.isEmpty())
        }
    }

    @Test fun `collapse revokes retained child immediately and renders only blank residual extent`() {
        withDrawer(listOf(tree("root", listOf(tree("child"))))) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(2500)
            layout(f.drawer)
            assertEquals(2, f.list.adapter!!.itemCount)
            val staleChild = holder(f.list, 1).content
            (arrow(f.list, 0).parent as View).performClick()
            assertEquals(2, f.list.adapter!!.itemCount)
            assertEquals(1, f.list.adapter!!.getItemViewType(1))
            staleChild.performClick()
            assertTrue(f.events.isEmpty())
            layout(f.drawer)
            val spacer = holder(f.list, 1)
            assertEquals(View.GONE, spacer.content.visibility)
            assertFalse(spacer.admitsActions)
            idle(2500)
            layout(f.drawer)
            assertEquals(1, f.list.adapter!!.itemCount)
        }
    }

    @Test fun `large subtree keeps recycled children bounded and preserves user scroll between frame and layout`() {
        withDrawer(listOf(tree("root", (1..1000).map { tree("child-$it") }))) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(128)
            layout(f.drawer)
            assertTrue(f.list.adapter!!.itemCount > f.list.childCount)
            assertTrue(f.list.childCount < 40)
            f.list.scrollBy(0, 160)
            layout(f.drawer)
            idle(16)
            // This delta happens after native frame publication and before the next requested layout.
            f.list.scrollBy(0, 73)
            val manager = f.list.layoutManager as LinearLayoutManager
            val position = manager.findFirstVisibleItemPosition()
            val identity = f.list.adapter!!.getItemId(position)
            val top = manager.getDecoratedTop(requireNotNull(manager.findViewByPosition(position)))
            layout(f.drawer)
            val after = manager.findFirstVisibleItemPosition()
            assertEquals(identity, f.list.adapter!!.getItemId(after))
            assertEquals(top, manager.getDecoratedTop(requireNotNull(manager.findViewByPosition(after))))
            assertTrue(f.list.childCount < 40)
        }
    }

    @Test fun `reentrant adapter observer queues replacement until current frontier batch completes`() {
        withDrawer(listOf(tree("root", (1..8).map { tree("child-$it") }))) { f ->
            val old = holder(f.list, 0).content
            val replacement = tree("replacement")
            var replaced = false
            f.list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                    if (replaced) return
                    replaced = true
                    val publishedCount = f.list.adapter!!.itemCount
                    f.drawer.render(f.state.copy(rootFolder = f.state.rootFolder.copy(children = persistentListOf(replacement))))
                    assertEquals(publishedCount, f.list.adapter!!.itemCount)
                    old.performClick()
                    assertTrue(f.events.isEmpty())
                }
            })
            (arrow(f.list, 0).parent as View).performClick()
            idle(160)
            layout(f.drawer)
            idle(32)
            layout(f.drawer)
            assertTrue(replaced)
            assertEquals(1, f.list.adapter!!.itemCount)
            holder(f.list, 0).content.performClick()
            assertEquals(listOf(DrawerContract.Event.OnFolderClick(replacement.displayFolder!!)), f.events)
        }
    }

    @Test fun `child attach during RecyclerView layout queues logical replacement safely`() {
        withDrawer(listOf(tree("root", listOf(tree("child"))))) { f ->
            val replacement = tree("replacement")
            var replaced = false
            f.list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    if (replaced || f.list.getChildAdapterPosition(view) != 1) return
                    assertTrue(f.list.isComputingLayout)
                    replaced = true
                    f.drawer.render(f.state.copy(rootFolder = f.state.rootFolder.copy(children = persistentListOf(replacement))))
                }
                override fun onChildViewDetachedFromWindow(view: View) = Unit
            })
            (arrow(f.list, 0).parent as View).performClick()
            idle(96)
            layout(f.drawer)
            idle(32)
            layout(f.drawer)
            assertTrue(replaced)
            assertEquals(1, f.list.adapter!!.itemCount)
            holder(f.list, 0).content.performClick()
            assertEquals(listOf(DrawerContract.Event.OnFolderClick(replacement.displayFolder!!)), f.events)
        }
    }

    @Test fun `selector retirement freezes current folder geometry and revokes callbacks`() {
        withDrawer(listOf(tree("root", listOf(tree("child"))))) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(64)
            layout(f.drawer)
            val oldPane = f.list.parent as View
            val child = holder(f.list, 1)
            val height = child.height
            assertTrue(height > 0 && height < child.content.height)
            f.drawer.render(f.state.copy(showAccountSelection = true))
            assertEquals(height, child.height)
            child.content.performClick()
            assertTrue(f.events.isEmpty())
            idle(32)
            assertNotNull(oldPane.parent)
            assertEquals(height, child.height)
            idle(2500)
            assertNull(oldPane.parent)
        }
    }

    @Test fun `stop local hide and save settle geometry while detach cancels the shared scope`() {
        withDrawer(listOf(tree("root", listOf(tree("child"))))) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(64)
            layout(f.drawer)
            f.owner.lifecycle.currentState = Lifecycle.State.CREATED
            layout(f.drawer)
            assertEquals(holder(f.list, 1).content.height, holder(f.list, 1).height)
            f.owner.lifecycle.currentState = Lifecycle.State.RESUMED
            (arrow(f.list, 0).parent as View).performClick()
            f.drawer.visibility = View.GONE
            f.drawer.onVisibilityAggregated(false)
            assertEquals(1, f.list.adapter!!.itemCount)
            f.drawer.visibility = View.VISIBLE
            f.drawer.onVisibilityAggregated(true)
            layout(f.drawer)
            (arrow(f.list, 0).parent as View).performClick()
            idle(64)
            f.drawer.saveHierarchyState(SparseArray<Parcelable>())
            layout(f.drawer)
            assertEquals(2, f.list.adapter!!.itemCount)
            assertEquals(holder(f.list, 1).content.height, holder(f.list, 1).height)
            val stale = holder(f.list, 1).content
            (f.drawer.parent as ViewGroup).removeView(f.drawer)
            stale.performClick()
            idle(2500)
            assertTrue(f.events.isEmpty())
        }
    }

    @Test fun `pending shrink rejects outside touch and cancels captured sequence before layout`() {
        val root = tree("root")
        withDrawer(listOf(root)) { f ->
            val viewport = holder(f.list, 0)
            val natural = viewport.content.height
            val seen = mutableListOf<Int>()
            viewport.content.setOnTouchListener { _, event -> seen += event.actionMasked; false }
            fun touch(action: Int, y: Float): Boolean {
                val now = android.os.SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, action, 12f, y, 0).apply {
                    source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                }
                try { return viewport.dispatchTouchEvent(event) } finally { event.recycle() }
            }

            viewport.geometry(1, natural, true)
            assertEquals(natural, viewport.height)
            assertFalse(touch(MotionEvent.ACTION_DOWN, 40f))
            assertFalse(touch(MotionEvent.ACTION_UP, 40f))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(seen.isEmpty())
            assertTrue(f.events.isEmpty())

            viewport.geometry(natural, natural, true)
            layout(f.drawer)
            assertTrue(touch(MotionEvent.ACTION_DOWN, 40f))
            viewport.geometry(1, natural, true)
            assertEquals(natural, viewport.height)
            assertTrue(seen.contains(MotionEvent.ACTION_CANCEL))
            assertFalse(touch(MotionEvent.ACTION_UP, 40f))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(f.events.isEmpty())

            assertTrue(touch(MotionEvent.ACTION_DOWN, 0.5f))
            assertTrue(touch(MotionEvent.ACTION_UP, 0.5f))
            // Both dispatches above occur before layout. Deliver the posted click after the
            // pending traversal releases its synchronization barrier.
            idle(16)
            assertEquals(listOf(DrawerContract.Event.OnFolderClick(root.displayFolder!!)), f.events)

            f.events.clear()
            seen.clear()
            viewport.geometry(natural, natural, true)
            layout(f.drawer)
            viewport.content.setOnTouchListener { _, event ->
                seen += event.actionMasked
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) viewport.geometry(1, natural, true)
                false
            }
            assertTrue(touch(MotionEvent.ACTION_DOWN, 40f))
            touch(MotionEvent.ACTION_CANCEL, 40f)
            assertEquals(1, seen.count { it == MotionEvent.ACTION_CANCEL })
            assertFalse(touch(MotionEvent.ACTION_UP, 40f))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(f.events.isEmpty())
        }
    }

    @Test fun `retained same-account async size changes animate while new roots and hidden updates settle`() {
        val child = tree("child")
        val root = tree("root", listOf(child))
        withDrawer(listOf(root)) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(2500)
            layout(f.drawer)
            assertEquals(2, f.list.adapter!!.itemCount)

            val added = tree("added")
            val larger = root.copy(children = persistentListOf(child, added))
            var current = f.state.copy(rootFolder = f.state.rootFolder.copy(children = persistentListOf(larger)))
            f.drawer.render(current)
            assertEquals(2, f.list.adapter!!.itemCount)
            idle(64)
            layout(f.drawer)
            val partial = holder(f.list, 2)
            assertTrue(partial.height > 0 && partial.height < partial.content.height)
            val height = partial.height
            current = current.copy(accounts = persistentListOf(account.copy(unreadMessageCount = 9)))
            f.drawer.render(current)
            layout(f.drawer)
            assertEquals(height, holder(f.list, 2).height)
            idle(2500)
            layout(f.drawer)
            assertEquals(3, f.list.adapter!!.itemCount)
            assertEquals(holder(f.list, 2).content.height, holder(f.list, 2).height)

            val stale = holder(f.list, 2).content
            current = current.copy(rootFolder = current.rootFolder.copy(children = persistentListOf(root)))
            f.drawer.render(current)
            assertEquals(3, f.list.adapter!!.itemCount)
            assertEquals(1, f.list.adapter!!.getItemViewType(2))
            stale.performClick()
            assertTrue(f.events.isEmpty())
            idle(2500)
            layout(f.drawer)
            assertEquals(2, f.list.adapter!!.itemCount)

            val fresh = tree("new-root")
            current = current.copy(rootFolder = current.rootFolder.copy(children = persistentListOf(root, fresh)))
            f.drawer.render(current)
            assertEquals(3, f.list.adapter!!.itemCount)
            layout(f.drawer)
            assertEquals(holder(f.list, 2).content.height, holder(f.list, 2).height)

            f.drawer.visibility = View.GONE
            f.drawer.onVisibilityAggregated(false)
            current = current.copy(rootFolder = current.rootFolder.copy(children = persistentListOf(larger, fresh)))
            f.drawer.render(current)
            assertEquals(4, f.list.adapter!!.itemCount)
            f.drawer.visibility = View.VISIBLE
            f.drawer.onVisibilityAggregated(true)
            layout(f.drawer)
            for (position in 0 until f.list.adapter!!.itemCount) {
                assertEquals(0, f.list.adapter!!.getItemViewType(position))
                assertEquals(holder(f.list, position).content.height, holder(f.list, position).height)
            }
        }
    }

    @Test fun `saving before final inserts lay out restores logical folder and offset after loading`() {
        val head = tree("head", (0 until 40).map { tree("child-$it") })
        val tails = listOf(tree("anchor")) + (1..20).map { tree("tail-$it") }
        withDrawer(listOf(head) + tails) { f ->
            (arrow(f.list, 0).parent as View).performClick()
            idle(64)
            layout(f.drawer)
            assertTrue(f.list.adapter!!.itemCount < 62)
            val anchorId = "anchor".hashCode().toLong()
            val anchorPosition = (0 until f.list.adapter!!.itemCount).single {
                f.list.adapter!!.getItemId(it) == anchorId
            }
            val manager = f.list.layoutManager as LinearLayoutManager
            manager.scrollToPositionWithOffset(anchorPosition, -13)
            layout(f.drawer)
            val first = manager.findFirstVisibleItemPosition()
            assertEquals(anchorId, f.list.adapter!!.getItemId(first))
            assertEquals(-13, manager.getDecoratedTop(requireNotNull(manager.findViewByPosition(first))) - f.list.paddingTop)

            // Saving settles the spring and queues inserts above this actual bound holder.
            // Do not traverse those inserts before saving RecyclerView's own hierarchy state.
            val saved = SparseArray<Parcelable>()
            f.drawer.saveHierarchyState(saved)
            assertEquals(62, f.list.adapter!!.itemCount)
            assertEquals(first, manager.findFirstVisibleItemPosition())
            (f.drawer.parent as ViewGroup).removeView(f.drawer)

            val activity = f.drawer.context as Activity
            val restored = NativeDrawerView(activity, f.events::add)
            try {
                restored.setViewTreeLifecycleOwner(f.owner)
                activity.setContentView(restored, ViewGroup.LayoutParams(320, 800))
                // Attach to the existing focused window before restoring any folder state.
                idle(16)
                assertTrue("restored drawer must attach", restored.isAttachedToWindow)
                assertTrue("restored drawer must inherit window focus", restored.hasWindowFocus())
                restored.onVisibilityAggregated(true)
                // Accounts may load before the selected account and its folder tree.
                restored.render(f.state.copy(selectedAccountId = null, rootFolder = DrawerContract.State().rootFolder))
                restored.restoreHierarchyState(saved)
                val list = restored.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
                assertEquals(0, list.adapter!!.itemCount)
                restored.render(f.state)
                layout(restored)
                assertReady(restored)
                val layoutManager = list.layoutManager as LinearLayoutManager
                val restoredFirst = layoutManager.findFirstVisibleItemPosition()
                assertEquals(62, list.adapter!!.itemCount)
                assertEquals(anchorId, list.adapter!!.getItemId(restoredFirst))
                assertEquals(-13, layoutManager.getDecoratedTop(
                    requireNotNull(layoutManager.findViewByPosition(restoredFirst)),
                ) - list.paddingTop)
            } finally {
                (restored.parent as? ViewGroup)?.removeView(restored)
            }
        }
    }

    @Test fun `picker cancellation and recreation restore the same folder only for its account`() {
        val accounts = (listOf(account) + (1..32).map {
            account.copy(id = AccountIdFactory.create(), name = "Account $it")
        }).toPersistentList()
        withDrawer((0..70).map { tree("folder-$it") }) { f ->
            val folders = f.state.copy(accounts = accounts)
            val picker = folders.copy(showAccountSelection = true)
            fun list(drawer: NativeDrawerView) =
                drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
            fun show(drawer: NativeDrawerView, state: DrawerContract.State) {
                drawer.render(state)
                idle(600)
                layout(drawer)
            }
            fun scroll(drawer: NativeDrawerView, index: Int, offset: Int) {
                (list(drawer).layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, offset)
                layout(drawer)
            }
            fun checkRow(drawer: NativeDrawerView, key: String, offset: Int) {
                val current = list(drawer)
                val manager = current.layoutManager as LinearLayoutManager
                val first = manager.findFirstVisibleItemPosition()
                assertEquals(key.hashCode().toLong(), current.adapter!!.getItemId(first))
                assertEquals(offset, manager.getDecoratedTop(requireNotNull(manager.findViewByPosition(first))) -
                    current.paddingTop)
            }

            show(f.drawer, folders)
            scroll(f.drawer, 35, -11)
            show(f.drawer, picker)
            checkRow(f.drawer, "account:" + account.id, 0)
            scroll(f.drawer, 12, -7)
            show(f.drawer, folders)
            checkRow(f.drawer, "folder-35", -11)
            show(f.drawer, picker)
            scroll(f.drawer, 14, -5)
            val saved = SparseArray<Parcelable>()
            f.drawer.saveHierarchyState(saved)
            (f.drawer.parent as ViewGroup).removeView(f.drawer)

            val activity = f.drawer.context as Activity
            val restored = NativeDrawerView(activity, f.events::add)
            try {
                restored.setViewTreeLifecycleOwner(f.owner)
                activity.setContentView(restored, ViewGroup.LayoutParams(320, 800))
                restored.restoreHierarchyState(saved)
                show(restored, picker)
                checkRow(restored, "account:" + accounts[14].id, -5)
                show(restored, folders)
                checkRow(restored, "folder-35", -11)
                show(restored, picker)
                show(restored, folders.copy(selectedAccountId = accounts[1].id))
                checkRow(restored, "folder-0", 0)
            } finally {
                (restored.parent as? ViewGroup)?.removeView(restored)
            }
        }
    }

    @Test fun `late unfocused selector update settles without replay after focus returns`() {
        withDrawer(listOf(tree("root"))) { f ->
            val previous = f.list.parent as View
            f.setWindowFocus(false)
            assertTrue(f.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            assertFalse(f.drawer.hasWindowFocus())
            f.drawer.render(f.state.copy(showAccountSelection = true))
            val selected = assertSettledSelector(f.drawer, previous)
            f.setWindowFocus(true)
            idle(64)
            assertSame(selected, assertSettledSelector(f.drawer, previous))
            assertTrue(f.events.isEmpty())

            // A new admitted transition still animates; resuming itself must not replay the old one.
            f.drawer.render(f.state)
            val incoming = f.drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list).parent as View
            assertTrue(incoming.translationY > 0f)
            assertNotNull(selected.parent)
            idle(400)
            assertSame(incoming, assertSettledSelector(f.drawer, selected))
        }
    }

    @Test fun `late hidden selector update settles without replay when drawer is shown`() {
        withDrawer(listOf(tree("root"))) { f ->
            val previous = f.list.parent as View
            f.drawer.visibility = View.GONE
            f.drawer.onVisibilityAggregated(false)
            assertTrue(f.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            assertFalse(f.drawer.isShown)
            f.drawer.render(f.state.copy(showAccountSelection = true))
            val selected = assertSettledSelector(f.drawer, previous)
            f.drawer.visibility = View.VISIBLE
            f.drawer.onVisibilityAggregated(true)
            layout(f.drawer)
            idle(64)
            assertReady(f.drawer)
            assertSame(selected, assertSettledSelector(f.drawer, previous))
            assertTrue(f.events.isEmpty())
        }
    }

    private fun assertSettledSelector(drawer: NativeDrawerView, previous: View): View {
        val pane = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list).parent as View
        assertNotSame(previous, pane)
        assertNull(previous.parent)
        assertEquals(1, (pane.parent as ViewGroup).childCount)
        assertEquals(0f, pane.translationY, 0f)
        assertEquals(1f, pane.alpha, 0f)
        return pane
    }

    @Test
    fun `expand folders opens all nested levels and leaves manual collapse available`() {
        val folders = listOf(tree("Parent", listOf(tree("Child", listOf(tree("Leaf"))))))
        withDrawer(folders, scale = 0f) { f ->
            val adapter = requireNotNull(f.list.adapter)
            assertEquals(1, adapter.itemCount)

            val expanded = f.state.copy(config = f.state.config.copy(expandAllFolder = true))
            f.drawer.render(expanded)
            layout(f.drawer, 280)
            assertEquals(3, adapter.itemCount)

            (arrow(f.list, 1).parent as View).performClick()
            assertEquals(2, adapter.itemCount)
            layout(f.drawer, 280)
            (arrow(f.list, 1).parent as View).performClick()
            assertEquals(3, adapter.itemCount)

            f.drawer.render(f.state)
            assertEquals(1, adapter.itemCount)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `large counts do not squeeze a deep folder title or its expander at twice the font size`() {
        var node = tree("Deep selectable folder", listOf(tree("Leaf")), unread = 2000, starred = 200)
        repeat(14) { level -> node = tree("Parent $level", listOf(node)) }
        // Trailing folders let the layout manager place the tested child at the visible top.
        val trailing = (1..20).map { tree("Other $it") }
        withDrawer(listOf(node) + trailing, scale = 0f, fontScale = 2f) { f ->
            f.drawer.render(f.state.copy(config = f.state.config.copy(expandAllFolder = true, showStarredCount = false)))
            layout(f.drawer, 210)
            val manager = f.list.layoutManager as LinearLayoutManager
            manager.scrollToPositionWithOffset(14, 0)
            layout(f.drawer, 210)
            val row = holder(f.list, 14)
            fun textView(label: String): TextView {
                val matches = arrayListOf<View>()
                row.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT)
                return matches.single() as TextView
            }
            fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
                row.offsetDescendantRectToMyCoords(view, it)
            }
            assertEquals(2f, row.resources.configuration.fontScale, 0f)
            val title = bounds(textView("Deep selectable folder"))
            assertTrue("Title $title in ${row.width}px row", title.width() >= 64)
            for (count in listOf("99+", "1k+")) {
                val label = textView(count)
                val badge = bounds(label)
                val geometry = "$count at $badge, measured text ${label.paint.measureText(count)}px " +
                    "at ${label.textSize}px, title $title, row ${row.width}×${row.height}, " +
                    "orientation ${row.content.orientation}"
                assertTrue(geometry, badge.top >= title.bottom && badge.bottom <= row.height)
                assertTrue(geometry, badge.left >= 0 && badge.right <= row.width && badge.width() > 0)
            }
            val expander = arrow(f.list, 14).parent as View
            assertTrue(expander.width >= 48 && expander.height >= 48)
        }
    }

    private fun tree(key: String, children: List<DisplayTreeFolder> = emptyList(), unread: Int = 0, starred: Int = 0) = DisplayTreeFolder(
        displayFolder = object : DisplayFolder {
            override val accountId = account.id
            override val folderId = key
            override val unreadMessageCount = unread
            override val starredMessageCount = starred
            override val pathDelimiter = "/"
        },
        displayName = key, totalUnreadCount = unread, totalStarredCount = starred,
        children = children.toPersistentList(),
    )

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }
    private data class Fixture(
        val drawer: NativeDrawerView,
        val list: RecyclerView,
        val events: MutableList<DrawerContract.Event>,
        val state: DrawerContract.State,
        val owner: Owner,
        val setWindowFocus: (Boolean) -> Unit,
    )

    private fun holder(list: RecyclerView, position: Int) =
        requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView as NativeDrawerFolderRow

    private fun arrow(list: RecyclerView, position: Int): View {
        fun find(view: View): View? {
            if (view is ImageView && (view.parent as? FrameLayout)?.isClickable == true) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return requireNotNull(find(holder(list, position)))
    }

    private fun layout(drawer: NativeDrawerView, width: Int = 320) {
        drawer.requestLayout()
        drawer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        drawer.layout(0, 0, width, 800)
    }

    private fun assertReady(drawer: NativeDrawerView) {
        assertTrue("drawer must attach to the decor", drawer.isAttachedToWindow)
        assertEquals("window must be visible", View.VISIBLE, drawer.windowVisibility)
        assertTrue("drawer and ancestors must be shown", drawer.isShown)
        assertTrue("drawer must have real window focus", drawer.hasWindowFocus())
        assertEquals(320, drawer.width)
        assertEquals(800, drawer.height)
        val visible = Rect()
        assertTrue("drawer must intersect the visible decor", drawer.getGlobalVisibleRect(visible))
        assertTrue(visible.width() > 0 && visible.height() > 0)
        val list = drawer.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
        assertTrue("RecyclerView must attach", list.isAttachedToWindow)
        assertTrue("RecyclerView must have a viewport", list.width > 0 && list.height > 0)
        assertTrue("RecyclerView must intersect the visible decor", list.getGlobalVisibleRect(visible))
        assertTrue(visible.width() > 0 && visible.height() > 0)
    }

    private fun idle(millis: Long) {
        require(millis >= 0)
        val looper = shadowOf(Looper.getMainLooper())
        val start = android.os.SystemClock.uptimeMillis()
        looper.idle()
        // Paused vsync deadlines are outside the Handler queue: deliver each frame, not one
        // late sample at the end of a large clock jump. Keep the requested elapsed time exact.
        var remaining = millis
        while (remaining > 0) {
            val step = minOf(16L, remaining)
            looper.idleFor(Duration.ofMillis(step))
            remaining -= step
        }
        assertEquals("frame stepping must not change elapsed time", start + millis, android.os.SystemClock.uptimeMillis())
    }

    private fun withDrawer(nodes: List<DisplayTreeFolder>, scale: Float = 1f, fontScale: Float? = null, block: (Fixture) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val bootstrapPaused = ShadowChoreographer.isPaused()
            try {
                ShadowChoreographer.setPaused(false)
                controller.setup().visible().windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(bootstrapPaused)
            }
            val context = controller.get()
            assertTrue("Activity must focus its visible decor before motion starts", context.window.decorView.hasWindowFocus())
            val resolver = context.contentResolver
            val scaleKey = Settings.Global.ANIMATOR_DURATION_SCALE
            val originalSetting = Settings.Global.getString(resolver, scaleKey)
            val originalScale = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float
            val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
            val paused = ShadowChoreographer.isPaused()
            val delay = ShadowChoreographer.getFrameDelay()
            var drawer: NativeDrawerView? = null
            try {
                ShadowChoreographer.setPaused(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                Settings.Global.putFloat(resolver, scaleKey, scale)
                setter.invoke(null, scale)
                resolver.notifyChange(Settings.Global.getUriFor(scaleKey), null)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(scale, readCachedAnimatorDurationScale(context), 0f)
                val events = mutableListOf<DrawerContract.Event>()
                val owner = Owner()
                val drawerContext = fontScale?.let { scale ->
                    ContextThemeWrapper(context, 0).apply {
                        applyOverrideConfiguration(Configuration().apply { this.fontScale = scale })
                    }
                } ?: context
                val active = NativeDrawerView(drawerContext, events::add)
                drawer = active
                active.setViewTreeLifecycleOwner(owner)
                context.setContentView(active, ViewGroup.LayoutParams(320, 800))
                assertTrue("drawer must attach before focus dispatch", active.isAttachedToWindow)
                controller.windowFocusChanged(true)
                active.onVisibilityAggregated(true)
                val state = initial.copy(rootFolder = initial.rootFolder.copy(children = nodes.toPersistentList()))
                active.render(state)
                layout(active)
                assertReady(active)
                val list = active.findViewById<RecyclerView>(DrawerApiR.id.navigation_drawer_native_list)
                block(Fixture(active, list, events, state, owner) { focused ->
                    controller.windowFocusChanged(focused)
                    idle(16)
                    assertEquals("fixture must deliver actual window focus", focused, active.hasWindowFocus())
                })
            } finally {
                drawer?.let { (it.parent as? ViewGroup)?.removeView(it) }
                try {
                    Settings.Global.putString(resolver, scaleKey, originalSetting)
                    setter.invoke(null, originalScale)
                    resolver.notifyChange(Settings.Global.getUriFor(scaleKey), null)
                    shadowOf(Looper.getMainLooper()).idle()
                } finally {
                    ShadowChoreographer.setFrameDelay(delay)
                    ShadowChoreographer.setPaused(paused)
                }
            }
        }
    }
}
