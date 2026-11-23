package app.smallthings.email.legacy.fragment

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import app.smallthings.email.legacy.ui.compose.NativeComposerPromptSheet

class ProgressDialogFragment : DialogFragment() {
    private var nativePrompt: NativeComposerPromptSheet? = null
    private var viewDestroyed = false
    private var cancelDelivered = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        viewDestroyed = false
        cancelDelivered = false
        val owner = NativeComposerPromptSheet.progress(
            requireActivity().window.decorView, args.getString(ARG_TITLE), args.getString(ARG_MESSAGE),
            canCancel = { isCancelable },
            onCancel = { dialog ->
                onCancel(dialog)
                dialog.dismiss()
            },
        )
        nativePrompt = owner
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        nativePrompt?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        nativePrompt?.setOwnerResumed(true)
    }

    override fun onPause() {
        nativePrompt?.setOwnerResumed(false)
        super.onPause()
    }

    override fun setCancelable(cancelable: Boolean) {
        super.setCancelable(cancelable)
        nativePrompt?.refreshCancellation()
    }

    override fun onCancel(dialog: DialogInterface) {
        if (!isCancelable || viewDestroyed || cancelDelivered) return
        cancelDelivered = true
        (activity as? CancelListener)?.onProgressCancel(this)
        super.onCancel(dialog)
    }

    override fun onDestroyView() {
        viewDestroyed = true
        nativePrompt?.close()
        nativePrompt = null
        super.onDestroyView()
    }

    interface CancelListener {
        fun onProgressCancel(fragment: ProgressDialogFragment)
    }

    companion object {
        private const val ARG_TITLE = "title"
        private const val ARG_MESSAGE = "message"

        fun newInstance(title: String?, message: String?): ProgressDialogFragment {
            return ProgressDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_TITLE, title)
                    putString(ARG_MESSAGE, message)
                }
            }
        }
    }
}
