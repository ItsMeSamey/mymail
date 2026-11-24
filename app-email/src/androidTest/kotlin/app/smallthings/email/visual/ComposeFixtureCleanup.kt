package app.smallthings.email.visual

import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.descendants
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.text.view.ParagraphView

/**
 * Leave through the real editor's Back/discard flow before removing its offline account.
 * Finishing the window directly would schedule an implicit draft write during fixture teardown.
 */
internal fun closeSyntheticComposer(host: MessageCompose, capture: WindowCapture, session: HomeOverviewVisualFixtures.Session) {
    session.assertOwnedAccountsOnly()
    check(IsolatedVisualDisplay.isActive())
    val decor = host.window.decorView
    val discard = host.getString(R.string.discard_action)
    val end = SystemClock.uptimeMillis() + 10_000
    var backRequested = false
    var discardAccepted = false
    while (SystemClock.uptimeMillis() < end) {
        val closed = capture.onMain {
            if (host.isDestroyed) return@onMain true
            if (host.isFinishing) return@onMain false
            if (decor.hasWindowFocus()) {
                if (!backRequested) {
                    IsolatedVisualDisplay.beforeLocalInput(host, decor)
                    host.onBackPressedDispatcher.onBackPressed()
                    backRequested = true
                }
                return@onMain false
            }
            val dialog = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().singleOrNull {
                it !== decor && it.display?.displayId == decor.display?.displayId &&
                    it.context.packageName == host.packageName && it.hasWindowFocus() && it.isAttachedToWindow
            } ?: return@onMain false
            IsolatedVisualDisplay.beforeLocalInput(host, dialog)
            val visible = Rect()
            val target = dialog.descendants.firstOrNull { v ->
                val text = when (v) { is TextView -> v.text; is ParagraphView -> v.getText(); else -> v.contentDescription }
                v.isShown && v.width > 0 && v.height > 0 && text?.toString() == discard &&
                    v.getLocalVisibleRect(visible) && !visible.isEmpty
            }
            if (backRequested && target != null && !discardAccepted) {
                check(target.getLocalVisibleRect(visible) && !visible.isEmpty)
                val origin = IntArray(2).also(dialog::getLocationInWindow)
                val point = IntArray(2).also(target::getLocationInWindow)
                val x = point[0] - origin[0] + visible.exactCenterX()
                val y = point[1] - origin[1] + visible.exactCenterY()
                check(x >= 0 && x < dialog.width && y >= 0 && y < dialog.height)
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        check(dialog.dispatchTouchEvent(event))
                    } finally { event.recycle() }
                }
                discardAccepted = true
            } else if (!backRequested) {
                // A failed assertion can leave the owned overflow menu or a previous dialog open.
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            }
            false
        }
        if (closed) return
        SystemClock.sleep(32)
    }
    error("The synthetic composer did not finish through its owned Back/discard flow.")
}
