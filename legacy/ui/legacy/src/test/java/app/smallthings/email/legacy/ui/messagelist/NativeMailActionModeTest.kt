package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMailActionModeTest : RobolectricTest() {
    private lateinit var controller: ActivityController<Host>
    private lateinit var host: Host
    private var destroyed = false

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        host = controller.get()
    }

    @After
    fun tearDown() {
        if (!destroyed) controller.pause().stop().destroy()
    }

    @Test
    fun `back finishes once and restores original toolbar and menu`() {
        val callback = SelectionCallback()
        val originalMenu = host.toolbar.menu
        var retired = 0
        val mode = NativeMailActionMode.start(host, host.toolbar, callback) { retired++ }!!
        assertEquals(View.GONE, host.toolbar.visibility)
        assertEquals(2, host.content.childCount)
        mode.title = "2 selected"
        assertEquals("2 selected", mode.title)

        host.onBackPressedDispatcher.onBackPressed()
        mode.finish()

        assertEquals(1, callback.destroyed)
        assertEquals(1, retired)
        assertEquals(View.VISIBLE, host.toolbar.visibility)
        assertEquals(1, host.content.childCount)
        assertSame(originalMenu, host.toolbar.menu)
    }

    @Test
    fun `prepared capability state and retained actions use same authoritative menu`() {
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.start(host, host.toolbar, callback) {}!!
        assertTrue(mode.menu.performIdentifierAction(ACTION, 0))
        assertEquals(1, callback.actions)
        callback.allowAction = false
        mode.invalidate()
        assertFalse(mode.menu.findItem(ACTION).isVisible)
        assertFalse(mode.menu.performIdentifierAction(ACTION, 0))
        assertEquals(1, callback.actions)
        callback.allowAction = true
        mode.invalidate()
        mode.menu.findItem(ACTION).isEnabled = false
        assertFalse(mode.menu.performIdentifierAction(ACTION, 0))
        assertEquals(1, callback.actions)
        mode.finish()
        mode.menu.performIdentifierAction(ACTION, 0)
        assertEquals(1, callback.actions)
    }

    @Test
    fun `rejected creation does not replace toolbar or send destroy callback`() {
        val callback = SelectionCallback().apply { accept = false }
        val mode = NativeMailActionMode.start(host, host.toolbar, callback) {}
        assertNull(mode)
        assertEquals(View.VISIBLE, host.toolbar.visibility)
        assertEquals(1, host.content.childCount)
        assertEquals(0, callback.destroyed)
    }

    @Test
    fun `owner destruction retires selection and stale menu callback`() {
        val callback = SelectionCallback()
        val mode = NativeMailActionMode.start(host, host.toolbar, callback) {}!!
        assertNotNull(mode)
        controller.pause().stop().destroy()
        destroyed = true
        assertEquals(1, callback.destroyed)
        mode.menu.performIdentifierAction(ACTION, 0)
        mode.finish()
        assertEquals(0, callback.actions)
        assertEquals(1, callback.destroyed)
    }

    @Test
    fun `finish during creation destroys accepted mode exactly once`() {
        val callback = SelectionCallback().apply { onCreate = { it.finish() } }
        assertNull(NativeMailActionMode.start(host, host.toolbar, callback) {})
        assertEquals(1, callback.destroyed)
        assertEquals(1, host.content.childCount)
        assertEquals(View.VISIBLE, host.toolbar.visibility)
    }

    @Test
    fun `nested prepare replacement stays current and restores normal chrome on finish`() {
        val modes = NativeMailActionMode.Controller(host) { host.toolbar }
        val replacementCallback = SelectionCallback()
        var replacement: NativeMailActionMode? = null
        val original = SelectionCallback().apply {
            onPrepare = { replacement = modes.start(replacementCallback) }
        }
        val result = modes.start(original)
        assertSame(replacement, result)
        assertEquals(1, original.destroyed)
        assertEquals(2, host.content.childCount)
        assertEquals(View.GONE, host.toolbar.visibility)
        result!!.finish()
        assertEquals(1, replacementCallback.destroyed)
        assertEquals(1, host.content.childCount)
        assertEquals(View.VISIBLE, host.toolbar.visibility)
    }

    @Test
    fun `nested destroy replacement supersedes older start request`() {
        val modes = NativeMailActionMode.Controller(host) { host.toolbar }
        val replacementCallback = SelectionCallback()
        var replacement: NativeMailActionMode? = null
        val original = SelectionCallback().apply {
            onDestroy = { replacement = modes.start(replacementCallback) }
        }
        modes.start(original)
        val superseded = SelectionCallback()
        val result = modes.start(superseded)
        assertSame(replacement, result)
        assertEquals(0, superseded.created)
        assertEquals(1, original.destroyed)
        assertEquals(2, host.content.childCount)
        result!!.finish()
        assertEquals(View.VISIBLE, host.toolbar.visibility)
        assertEquals(1, replacementCallback.destroyed)
    }

    class Host : AppCompatActivity() {
        lateinit var toolbar: NativeMailToolbar
        lateinit var content: LinearLayout

        override fun onCreate(state: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
            super.onCreate(state)
            content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            toolbar = NativeMailToolbar(this)
            content.addView(toolbar, LinearLayout.LayoutParams(-1, 64))
            setContentView(content)
        }
    }

    private class SelectionCallback : ActionMode.Callback {
        var accept = true
        var allowAction = true
        var actions = 0
        var created = 0
        var destroyed = 0
        var onCreate: ((ActionMode) -> Unit)? = null
        var onPrepare: (() -> Unit)? = null
        var onDestroy: (() -> Unit)? = null

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            created++
            menu.add(Menu.NONE, ACTION, 0, "Archive").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            onCreate?.invoke(mode)
            return accept
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.findItem(ACTION).isVisible = allowAction
            onPrepare?.invoke()
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            actions++
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            destroyed++
            onDestroy?.invoke()
        }
    }

    private companion object {
        const val ACTION = 9001
    }
}
