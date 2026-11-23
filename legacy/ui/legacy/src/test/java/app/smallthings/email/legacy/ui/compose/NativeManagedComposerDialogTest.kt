package app.smallthings.email.legacy.ui.compose

import android.app.Activity
import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.ui.R
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector

/** Synthetic managed owner: real framework cache, save/restore, window and native control dispatch. */
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Suppress("DEPRECATION")
class NativeManagedComposerDialogTest : RobolectricTest() {
    private val controllers = mutableListOf<ActivityController<ManagedPromptActivity>>()

    private fun createOwner(state: Bundle? = null): ManagedPromptActivity {
        val controller = Robolectric.buildActivity(ManagedPromptActivity::class.java)
        controllers += controller
        controller.create(state).start()
        if (state != null) controller.restoreInstanceState(state)
        controller.resume().visible()
        return controller.get()
    }

    // Robolectric 4.17 ShadowActivity uses a separate dialogForId map and removeDialog does not
    // dismiss. Direct calls exercise Android's real mManagedDialogs cache and saved-state protocol.
    private fun Activity.showManagedDialog(id: Int) {
        assertTrue(reflector(FrameworkManagedDialogs::class.java, this).showDialog(id, null))
    }

    private fun Activity.dismissManagedDialog(id: Int) {
        reflector(FrameworkManagedDialogs::class.java, this).dismissDialog(id)
    }

    private fun Activity.removeManagedDialog(id: Int) {
        reflector(FrameworkManagedDialogs::class.java, this).removeDialog(id)
    }

    private fun focus(dialog: Dialog) {
        val decor = dialog.window!!.decorView
        // Measuring alone does not attach a window. Execute real queued traversal tasks, including
        // a future initial frame, but stop immediately on attachment rather than draining animations.
        awaitWindowState("Dialog decor did not attach") { decor.isAttachedToWindow }
        assertTrue(decor.isAttachedToWindow)
        decor.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        val root = requireNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        shadowRoot.callWindowFocusChanged(true)
        awaitWindowState("Dialog window did not receive focus") { decor.hasWindowFocus() }
        assertTrue(decor.hasWindowFocus())
    }

    /** The restoration case must save and restore at the same actual WindowManager viewport. */
    private fun focusAtWindowLayout(dialog: Dialog) {
        val decor = dialog.window!!.decorView
        awaitWindowState("Dialog decor did not attach") { decor.isAttachedToWindow }
        val root = requireNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        shadowRoot.callWindowFocusChanged(true)
        awaitWindowState("Dialog window did not receive focus") { decor.hasWindowFocus() }
        var layoutCompleted = false
        val observer = decor.viewTreeObserver
        val listener = ViewTreeObserver.OnPreDrawListener {
            layoutCompleted = true
            true
        }
        observer.addOnPreDrawListener(listener)
        try {
            decor.requestLayout()
            decor.invalidate()
            awaitWindowState("Dialog did not complete a real layout") { layoutCompleted && !decor.isLayoutRequested }
        } finally {
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        }
        assertTrue(decor.isAttachedToWindow)
        assertTrue(decor.hasWindowFocus())
        assertTrue(decor.width > 0 && decor.height > 0)
    }

    private fun awaitWindowState(message: String, ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(32) {
            if (ready()) return
            main.runOneTask()
        }
        assertTrue(message, ready())
    }

    @After
    fun destroyOwners() {
        controllers.forEach { controller ->
            if (!controller.get().isDestroyed) controller.pause().stop().destroy()
        }
    }

    @Test
    fun `managed dismiss then show reuses real window and controls with original callback snapshot`() {
        val owner = createOwner()
        owner.snapshot = "initial"
        owner.showManagedDialog(1)
        val dialog = owner.lastDialog!!
        assertSame(dialog, ShadowDialog.getLatestDialog())
        val window = dialog.window
        val button = dialog.findViewById<View>(android.R.id.button1)
        owner.dismissManagedDialog(1)
        owner.snapshot = "changed"
        owner.showManagedDialog(1)
        assertSame(dialog, owner.lastDialog)
        assertSame(dialog, ShadowDialog.getLatestDialog())
        assertSame(window, dialog.window)
        assertSame(button, dialog.findViewById<View>(android.R.id.button1))
        assertSame(owner, dialog.ownerActivity)
        assertEquals(1, owner.creations)
        focus(dialog)
        assertTrue(button.performClick())
        assertTrue(button.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("initial"), owner.results)
        assertFalse(dialog.isShowing)
        owner.showManagedDialog(1)
        focus(dialog)
        assertTrue(button.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("initial", "initial"), owner.results)
    }

    @Test
    fun `hide retains logical showing same window list adapter and selection`() {
        val owner = createOwner()
        owner.showManagedDialog(2)
        val dialog = owner.lastDialog!!
        focus(dialog)
        val window = dialog.window
        val list = dialog.findViewById<ListView>(android.R.id.list)
        val adapter = list.adapter
        list.setSelectionFromTop(20, -11)
        focus(dialog)
        val firstPosition = list.firstVisiblePosition
        val firstTop = list.getChildAt(0).top
        assertTrue(firstPosition > 0)
        dialog.hide()
        assertTrue(dialog.isShowing)
        assertEquals(View.GONE, window!!.decorView.visibility)
        owner.showManagedDialog(2)
        focus(dialog)
        assertSame(window, dialog.window)
        assertSame(list, dialog.findViewById<ListView>(android.R.id.list))
        assertSame(adapter, list.adapter)
        assertEquals(firstPosition, list.firstVisiblePosition)
        assertEquals(firstTop, list.getChildAt(0).top)
        assertEquals(View.VISIBLE, window.decorView.visibility)
        assertEquals(1, owner.creations)
    }

    @Test
    fun `removeDialog retires framework cache and creates a fresh callback snapshot`() {
        val owner = createOwner()
        owner.showManagedDialog(1)
        val first = owner.lastDialog!!
        owner.removeManagedDialog(1)
        assertFalse(first.isShowing)
        owner.snapshot = "replacement"
        owner.showManagedDialog(1)
        assertNotSame(first, owner.lastDialog)
        assertNotSame(first.window, owner.lastDialog!!.window)
        focus(owner.lastDialog!!)
        owner.lastDialog!!.findViewById<View>(android.R.id.button1).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("replacement"), owner.results)
        assertEquals(2, owner.creations)
    }

    @Test
    fun `framework saves hidden logical showing and restores managed window`() {
        val owner = createOwner()
        owner.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        owner.showManagedDialog(2)
        val old = owner.lastDialog!!
        focusAtWindowLayout(old)
        val oldList = old.findViewById<ListView>(android.R.id.list)
        oldList.setSelectionFromTop(20, -11)
        focusAtWindowLayout(old)
        val firstPosition = oldList.firstVisiblePosition
        val firstTop = oldList.getChildAt(0).top
        val viewportWidth = oldList.width
        val viewportHeight = oldList.height
        val selectedPosition = oldList.selectedItemPosition
        val touchMode = oldList.isInTouchMode
        assertTrue(viewportWidth > 0 && viewportHeight > 0)
        assertTrue(firstPosition > 0)
        assertTrue(firstPosition + oldList.childCount < oldList.adapter.count)
        println("Managed viewport before save: first=$firstPosition top=$firstTop " +
            "size=$viewportWidth x $viewportHeight selected=$selectedPosition touch=$touchMode")
        old.hide()
        val state = Bundle()
        controllers.last().pause().saveInstanceState(state).stop().destroy()
        val savedDialogs = requireNotNull(state.getBundle("android:savedDialogs"))
        assertArrayEquals(intArrayOf(2), savedDialogs.getIntArray("android:savedDialogIds"))
        assertNotNull(savedDialogs.getBundle("android:dialog_2"))
        val restored = createOwner(state)
        val dialog = restored.lastDialog!!
        assertEquals(1, restored.creations)
        assertTrue(dialog.isShowing)
        assertSame(restored, dialog.ownerActivity)
        assertNotSame(old.window, dialog.window)
        assertEquals(View.VISIBLE, dialog.window!!.decorView.visibility)
        assertTrue(dialog.findViewById<ListView>(android.R.id.list).adapter.isEnabled(1))
        assertFalse(dialog.findViewById<ListView>(android.R.id.list).adapter.isEnabled(0))
        focusAtWindowLayout(dialog)
        val restoredList = dialog.findViewById<ListView>(android.R.id.list)
        println("Managed viewport after restore: first=${restoredList.firstVisiblePosition} " +
            "top=${restoredList.getChildAt(0).top} size=${restoredList.width} x ${restoredList.height} " +
            "selected=${restoredList.selectedItemPosition} touch=${restoredList.isInTouchMode}")
        assertEquals(viewportWidth, restoredList.width)
        assertEquals(viewportHeight, restoredList.height)
        assertEquals(selectedPosition, restoredList.selectedItemPosition)
        assertEquals(touchMode, restoredList.isInTouchMode)
        assertTrue(restoredList.firstVisiblePosition + restoredList.childCount < restoredList.adapter.count)
        assertEquals(firstPosition, restoredList.firstVisiblePosition)
        assertEquals(firstTop, restoredList.getChildAt(0).top)
    }

    @Test
    fun `disabled identity header cannot trigger callback but original enabled position does`() {
        val owner = createOwner()
        owner.showManagedDialog(2)
        val dialog = owner.lastDialog!!
        focus(dialog)
        val list = dialog.findViewById<ListView>(android.R.id.list)
        list.performItemClick(list.getChildAt(0), 0, 0)
        assertTrue(owner.positions.isEmpty())
        assertTrue(dialog.isShowing)
        list.performItemClick(list.getChildAt(1), 1, 1)
        assertEquals(listOf(1), owner.positions)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun `cancel and dismissal use framework listeners once with actual cached dialog identity`() {
        val owner = createOwner()
        owner.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        owner.showManagedDialog(1)
        val dialog = owner.lastDialog!!
        assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        var cancelled: DialogInterface? = null
        var dismissals = 0
        dialog.setOnCancelListener { cancelled = it }
        dialog.setOnDismissListener { assertSame(dialog, it); dismissals++ }
        dialog.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(dialog, cancelled)
        assertEquals(1, dismissals)
        assertTrue(owner.results.isEmpty())
        owner.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        owner.showManagedDialog(1)
        assertEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, dismissals)
        assertTrue(owner.results.isEmpty())
    }

    @Test
    fun `pending native key press is cancelled when owner pauses`() {
        val owner = createOwner()
        owner.showManagedDialog(1)
        val dialog = owner.lastDialog!!
        focus(dialog)
        val button = dialog.findViewById<View>(android.R.id.button1)
        assertTrue(button.requestFocus())
        assertTrue(button.hasFocus())
        assertTrue(button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        controllers.last().pause().resume()
        focus(dialog)
        button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(owner.results.isEmpty())
        button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        button.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("initial"), owner.results)
    }

    @Test
    fun `paused or hidden owner rejects actions without consuming later action`() {
        val owner = createOwner()
        owner.showManagedDialog(1)
        val dialog = owner.lastDialog!!
        val button = dialog.findViewById<View>(android.R.id.button1)
        focus(dialog)
        controllers.last().pause()
        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(owner.results.isEmpty())
        controllers.last().resume()
        dialog.hide()
        button.performClick()
        owner.showManagedDialog(1)
        focus(dialog)
        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("initial"), owner.results)
    }
}

@Suppress("DEPRECATION")
class ManagedPromptActivity : AppCompatActivity() {
    var creations = 0
    var lastDialog: Dialog? = null
    var snapshot = "initial"
    val results = mutableListOf<String>()
    val positions = mutableListOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Legacy_Test)
        super.onCreate(savedInstanceState)
    }

    override fun onCreateDialog(id: Int): Dialog {
        creations++
        val captured = snapshot
        val builder = NativeManagedComposerDialogBuilder(this).setTitle(R.string.send_as)
        if (id == 2) {
            val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1,
                listOf("Account header") + (1..40).map { "Identity $it" }) {
                override fun areAllItemsEnabled() = false
                override fun isEnabled(position: Int) = position != 0
            }
            builder.setAdapter(adapter) { _, position -> positions += position }
        } else {
            builder.setMessage(R.string.dialog_confirm_delete_message)
                .setPositiveButton(android.R.string.ok) { _, _ -> results += captured }
                .setNegativeButton(android.R.string.cancel) { _, _ -> results += "cancel-button" }
        }
        return builder.create().also { lastDialog = it }
    }
}

/** Bypass only Robolectric's substitute cache, not any application or framework dialog behavior. */
@ForType(Activity::class)
private interface FrameworkManagedDialogs {
    @Direct fun showDialog(id: Int, args: Bundle?): Boolean
    @Direct fun dismissDialog(id: Int)
    @Direct fun removeDialog(id: Int)
}
