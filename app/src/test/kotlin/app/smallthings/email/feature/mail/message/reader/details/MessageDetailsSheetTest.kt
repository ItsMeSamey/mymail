package app.smallthings.email.legacy.ui.messagedetails

import android.app.Application
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.smallthingz.ui.NativeBoundedDialog

private fun focusAttachedWindow(dialog: android.app.Dialog) {
    val root = requireNotNull(dialog.window).decorView
    val looper = shadowOf(Looper.getMainLooper())
    repeat(64) {
        if (root.isAttachedToWindow && View::class.java.getMethod("getViewRootImpl").invoke(root) != null) {
            val viewRoot = View::class.java.getMethod("getViewRootImpl").invoke(root)
            Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(true)
            looper.idleFor(java.time.Duration.ofMillis(32))
            return
        }
        looper.idleFor(java.time.Duration.ofMillis(16))
    }
    error("Dialog attachment failed: showing=" + dialog.isShowing + " decor=" + root.isAttachedToWindow)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class MessageDetailsSheetTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun boundedRowsRecycleAndStayOwnedByTheLiveDetailsWindow() {
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            var dismissed = 0
            val sheet = MessageDetailsSheet(activity, { dismissed++ }, NativeSheetEdge.TOP)
            val list = sheet.recyclerView
            val adapter = FolderRows()
            list.adapter = adapter
            sheet.content.findViewById<View>(R.id.message_details_progress).visibility = View.GONE
            list.visibility = View.VISIBLE
            sheet.dialog.show()
            sheet.setOwnerResumed(true)
            focusAttachedWindow(sheet.dialog)
            assertTrue("active=" + sheet.dialog.isShowing + " focus=" + sheet.content.hasWindowFocus() +
                " visible=" + sheet.content.windowVisibility + " shown=" + sheet.content.isShown, sheet.acceptsContentAction())
            val panel = sheet.content.parent as NativeBoundedDialog
            fun layoutPanel() {
                panel.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            }
            layoutPanel()
            assertTrue(list.height in 1 until 480)
            assertSame(sheet.content, list.parent)
            assertFalse(list.parent is ScrollView)
            assertTrue(adapter.created in 1 until adapter.itemCount)
            assertTrue(list.canScrollVertically(1))
            list.scrollToPosition(83)
            layoutPanel()
            assertNotNull(list.findViewHolderForAdapterPosition(83))
            assertTrue(list.canScrollVertically(-1))
            assertTrue(adapter.created < adapter.itemCount)
            val window = requireNotNull(sheet.dialog.window)
            assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(Gravity.TOP, window.attributes.gravity and Gravity.VERTICAL_GRAVITY_MASK)
            sheet.setOwnerResumed(false)
            assertFalse(sheet.acceptsContentAction())
            sheet.setOwnerResumed(true)
            @Suppress("DEPRECATION")
            sheet.dialog.onBackPressed()
            app.smallthings.email.core.android.testing.advancePausedFrames(400)
            assertFalse(sheet.dialog.isShowing)
            assertEquals(1, dismissed)
            sheet.close()
            sheet.close()
            assertNull(list.adapter)
        }
    }

    private class FolderRows : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var created = 0
        override fun getItemCount() = 150
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            created++
            val row = LayoutInflater.from(parent.context).inflate(R.layout.message_details_folder_name_item, parent, false)
            return object : RecyclerView.ViewHolder(row) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.findViewById<TextView>(R.id.folder_name).text = "Folder " + position
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EditorSheetBackTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun platformBackReturnsToTheEditorBeforeTheLiveSheet() {
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val appInfo = org.robolectric.RuntimeEnvironment.getApplication().applicationInfo
        android.content.pm.ApplicationInfo::class.java.getMethod("setEnableOnBackInvokedCallback", Boolean::class.javaPrimitiveType)
            .invoke(appInfo, true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val editor = android.widget.EditText(activity)
            var dismissals = 0
            val sheet = app.smallthings.email.core.ui.dialog.PortableDialogWindow(
                activity, activity.window, "Choose folder", "", "", null, androidx.appcompat.R.attr.isLightTheme,
                contentSlots = app.smallthings.email.core.ui.dialog.SheetContentSlots(editor),
            ) { dismissals++ }
            sheet.useEditorBackPriority()
            sheet.dialog.show()
            sheet.setOwnerResumed(true)
            focusAttachedWindow(sheet.dialog)
            sheet.setContentTitle("Create folder")
            assertTrue(editor.requestFocus())
            val dispatcher = sheet.dialog.onBackInvokedDispatcher
            val actual = dispatcher.javaClass.getDeclaredField("mActualDispatcher").run {
                isAccessible = true
                requireNotNull(get(dispatcher)) { "The platform dispatcher must be attached to the live dialog" }
            }
            val top = actual.javaClass.getDeclaredMethod("getTopCallback").apply { isAccessible = true }
            val application = top.invoke(actual) as android.window.OnBackInvokedCallback
            var keyboard = 0
            val ime = android.window.OnBackInvokedCallback { keyboard++ }
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ime)
            assertSame(ime, top.invoke(actual))
            ime.onBackInvoked()
            assertEquals(1, keyboard)
            assertEquals(0, dismissals)
            assertTrue(sheet.dialog.isShowing)
            dispatcher.unregisterOnBackInvokedCallback(ime)
            assertSame(application, top.invoke(actual))
            application.onBackInvoked()
            app.smallthings.email.core.android.testing.advancePausedFrames(400)
            assertEquals(1, dismissals)
            assertFalse(sheet.dialog.isShowing)
            sheet.close()
        }
    }
}
