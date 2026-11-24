package app.smallthings.email.visual

import android.app.Activity
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import smallthingz.ui.text.view.ParagraphView

/** Actual account setting; accept/cancel affect only the temporary Demo account. */
internal object ModernEditorVisualFixture {
    fun exercise(host: Activity, capture: WindowCapture) {
        val root = host.window.decorView as ViewGroup
        fun label(key: String) = host.getString(host.resources.getIdentifier(key, "string", host.packageName).also { check(it != 0) })
        val title = label("account_settings_quote_prefix_label")
        val cancel = label("core_ui_setting_dialog_button_cancel")
        val accept = label("core_ui_setting_dialog_button_accept")
        fun open(): Pair<ViewGroup, EditText> {
            val row = await("Quote prefix setting") { capture.onMain {
                val view = root.descendants.firstOrNull { text(it) == title }
                if (view != null) {
                    view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
                    view.takeIf(::visible)
                } else {
                    val scroll = root.descendants.firstOrNull { visible(it) && it.canScrollVertically(1) && (it is ScrollView || it is RecyclerView) }
                    scroll?.let { it.scrollBy(0, maxOf(1, it.height / 2)) }
                    null
                }
            } }
            capture.onMain { tap(host, root, row) }
            return await("focused real settings editor") { capture.onMain {
                val dialog = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().singleOrNull {
                    it !== root && it.display?.displayId == root.display?.displayId && it.context.packageName == host.packageName &&
                        it.isAttachedToWindow && it.hasWindowFocus() && visible(it)
                } ?: return@onMain null
                dialog.descendants.filterIsInstance<EditText>().singleOrNull(::visible)?.let { dialog to it }
            } }
        }
        fun close(dialog: ViewGroup, action: String) {
            val target = await(action) { capture.onMain { dialog.descendants.firstOrNull { visible(it) && text(it) == action } } }
            capture.onMain { tap(host, dialog, target) }
            await("editor closed") { capture.onMain { host.takeIf { !dialog.isAttachedToWindow && root.hasWindowFocus() } } }
        }
        val (first, editor) = open()
        val original = capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, first)
            editor.isCursorVisible = false
            editor.text.toString().also { editor.setText(">> preview") }
        }
        capture.captureViewWindow(host, first, "settings-quote-editor")
        close(first, cancel)
        val (second, reopened) = open()
        capture.onMain {
            check(reopened.text.toString() == original) { "Cancel persisted the draft" }
            IsolatedVisualDisplay.beforeLocalInput(host, second)
            reopened.setText(">> preview")
        }
        close(second, accept)
        val (third, committed) = open()
        capture.onMain {
            check(committed.text.toString() == ">> preview") { "Accept did not update the synthetic setting" }
            IsolatedVisualDisplay.beforeLocalInput(host, third)
            committed.setText(original)
        }
        close(third, accept)
    }

    private fun text(view: View): String? = when (view) {
        is TextView -> view.text
        is ParagraphView -> view.getText()
        else -> view.contentDescription
    }?.toString()

    private fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(Rect())

    private fun tap(host: Activity, root: ViewGroup, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(host, root)
        val rect = Rect().also { check(target.getGlobalVisibleRect(it)) }
        val origin = IntArray(2).also(root::getLocationOnScreen)
        val x = rect.exactCenterX() - origin[0]
        val y = rect.exactCenterY() - origin[1]
        check(x >= 0 && y >= 0 && x < root.width && y < root.height)
        val time = SystemClock.uptimeMillis()
        for (kind in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), kind, x, y, 0)
            try {
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                check(root.dispatchTouchEvent(event))
            } finally { event.recycle() }
        }
    }

    private fun <T : Any> await(state: String, find: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do { find()?.let { return it }; SystemClock.sleep(40) } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $state")
    }
}
