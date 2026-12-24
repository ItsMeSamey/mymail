package app.smallthings.email.legacy.view

import android.content.DialogInterface
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.fragment.app.DialogFragment
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.compose.SimpleHighlightView

open class HighlightDialogFragment : DialogFragment() {
    private var highlight: SimpleHighlightView? = null

    protected open fun highlightViewInBackground() {
        if (highlight != null) return
        val args = arguments ?: return
        if (!args.containsKey(ARG_HIGHLIGHT_VIEW)) return
        val host = requireActivity()
        val target = host.findViewById<View>(args.getInt(ARG_HIGHLIGHT_VIEW)) ?: return
        highlight = SimpleHighlightView.createAndInsert(host, target, R.style.MessageComposeHighlight)
    }

    override fun onStart() {
        super.onStart()
        activity?.currentFocus?.let { focused ->
            focused.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(focused.windowToken, 0)
        }
        highlightViewInBackground()
        dialog?.window?.setDimAmount(BACKGROUND_DIM_AMOUNT)
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        removeHighlight()
    }

    override fun onDestroyView() {
        removeHighlight()
        super.onDestroyView()
    }

    private fun removeHighlight() {
        highlight?.remove()
        highlight = null
    }

    companion object {
        const val ARG_HIGHLIGHT_VIEW = "highlighted_view"
        const val BACKGROUND_DIM_AMOUNT = 0.25f
    }
}
