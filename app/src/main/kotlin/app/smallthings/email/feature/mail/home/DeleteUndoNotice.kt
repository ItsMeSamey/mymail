package app.smallthings.email.legacy.activity

import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.NativeNotice

internal class DeleteUndoNotice(private val anchor: View, private val model: DeleteUndoViewModel) :
    View.OnAttachStateChangeListener {
    private var current: NativeNotice? = null
    private var chooserVisible = false
    private val attachedSheets = mutableSetOf<View>()

    override fun onViewAttachedToWindow(view: View) {
        attachedSheets.add(view)
        abandonCoveredOutbox()
    }

    override fun onViewDetachedFromWindow(view: View) {
        attachedSheets.remove(view)
        if (attachedSheets.isEmpty()) showFailures()
    }

    private fun abandonCoveredOutbox(): Boolean {
        if ((!chooserVisible && attachedSheets.isEmpty()) || model.current?.holdsOutbox != true) return false
        detach()
        model.abandon()
        return true
    }

    fun setChooserVisible(visible: Boolean) {
        if (chooserVisible == visible) return
        chooserVisible = visible
        if (visible) detach()
        show()
        if (!visible) showFailures()
    }

    fun detach() {
        val notice = current
        current = null
        notice?.dismiss()
    }

    fun show() {
        val group = model.current ?: return
        if (abandonCoveredOutbox() || chooserVisible) return
        detach()
        val text = anchor.resources.getQuantityString(R.plurals.mail_delete_pending, group.count, group.count)
        val notice = NativeNotice.make(anchor, text, 5000)
        current = notice
        notice.setAction(R.string.mail_delete_undo) { if (model.current === group) model.undo() }
        notice.addCallback(object : NativeNotice.Callback() {
            override fun onDismissed(notice: NativeNotice, event: Int) {
                if (current !== notice) return
                current = null
                if (model.current === group) {
                    if (event == NativeNotice.Callback.DISMISS_EVENT_TIMEOUT || event == NativeNotice.Callback.DISMISS_EVENT_SWIPE) {
                        model.submit()
                    } else {
                        model.abandon()
                    }
                }
                showFailures()
            }
        })
        notice.show()
    }

    fun showFailures() {
        if (current != null || chooserVisible || attachedSheets.isNotEmpty()) return
        val failed = model.consumeFailures()
        if (failed == 0) return
        val text = anchor.resources.getQuantityString(R.plurals.mail_delete_unavailable, failed, failed)
        NativeNotice.make(anchor, text, NativeNotice.LENGTH_LONG).show()
    }
}
