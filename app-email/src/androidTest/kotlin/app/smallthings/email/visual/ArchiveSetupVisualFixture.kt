package app.smallthings.email.visual

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

/** Exercise the real folder setup sheet with an offline Demo account. Only cancel the draft. */
internal object ArchiveSetupVisualFixture {
    fun exercise(host: FragmentActivity, session: HomeOverviewVisualFixtures.Session, capture: WindowCapture) {
        session.assertOwnedAccountsOnly()
        check(IsolatedVisualDisplay.isActive())
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
            GlobalContext.get().get<SetupArchiveFolderDialogFragmentFactory>()
                .show(session.accountId.toString(), host.supportFragmentManager)
        }
        val sheet = await("focused archive setup dialog") { capture.onMain {
            host.supportFragmentManager.fragments.filterIsInstance<DialogFragment>().singleOrNull()
                ?.dialog?.takeIf { it.isShowing && it.window?.decorView?.hasWindowFocus() == true }
        } }
        val decor = capture.onMain { sheet.window!!.decorView as ViewGroup }
        fun visible(v: View) = v.isShown && v.width > 0 && v.height > 0 && v.getGlobalVisibleRect(Rect())
        fun action(key: String): View {
            val text = host.getString(host.resources.getIdentifier(key, "string", host.packageName).also { check(it != 0) })
            return await(key) { capture.onMain {
                decor.descendants.firstOrNull { v ->
                    val value = when (v) { is TextView -> v.text; is ParagraphView -> v.getText(); else -> v.contentDescription }
                    visible(v) && value?.toString() == text &&
                        generateSequence(v) { it.parent as? View }.any { it.isClickable && it.isEnabled }
                }
            } }
        }
        fun tap(target: View) = capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, decor)
            val r = Rect().also { check(target.getGlobalVisibleRect(it)) }
            val o = IntArray(2).also(decor::getLocationOnScreen)
            val x = r.exactCenterX() - o[0]
            val y = r.exactCenterY() - o[1]
            check(x >= 0 && y >= 0 && x < decor.width && y < decor.height)
            val time = SystemClock.uptimeMillis()
            for (kind in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), kind, x, y, 0)
                try {
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    check(decor.dispatchTouchEvent(event))
                } finally { event.recycle() }
            }
        }
        try {
            val setup = action("setup_archive_folder_dialog_set_archive_folder")
            capture.captureDialog(host, sheet, "archive-folder-prompt")
            tap(setup)
            val create = action("setup_archive_folder_dialog_create_new_folder")
            capture.captureDialog(host, sheet, "archive-folder-choice")
            tap(create)
            val editor = await("new folder draft field") { capture.onMain {
                decor.descendants.filterIsInstance<EditText>().singleOrNull(::visible)
            } }
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(host, decor)
                editor.isCursorVisible = false
                editor.setText("Offline archive preview")
            }
            val cancel = action("setup_archive_folder_dialog_cancel")
            capture.captureDialog(host, sheet, "archive-folder-name")
            tap(cancel)
            await("archive draft cancelled") { capture.onMain { host.takeIf { !sheet.isShowing && it.window.decorView.hasWindowFocus() } } }
        } finally {
            capture.onMain { if (sheet.isShowing) sheet.cancel() }
        }
    }

    private fun <T : Any> await(state: String, read: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do { read()?.let { return it }; SystemClock.sleep(32) } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $state")
    }
}
