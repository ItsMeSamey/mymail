package app.smallthings.email.legacy.fragment

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import app.smallthings.email.core.ui.dialog.NativeSheetEdge

class ConfirmationDialogFragment : DialogFragment(), DialogInterface.OnClickListener {
    private var sheet: NativeLegacyDialogSheet? = null
    private var viewDestroyed = false
    private var decisionDelivered = false

    interface ConfirmationDialogFragmentListener {
        fun doPositiveClick(dialogId: Int)
        fun doPositiveClick(dialogId: Int, arguments: Bundle) = doPositiveClick(dialogId)
        fun doNegativeClick(dialogId: Int)
        fun doNegativeClick(dialogId: Int, arguments: Bundle) = doNegativeClick(dialogId)
        fun dialogCancelled(dialogId: Int)
        fun dialogCancelled(dialogId: Int, arguments: Bundle) = dialogCancelled(dialogId)
    }

    // Existing callers use either an activity listener or an AndroidX target fragment.
    @Suppress("DEPRECATION")
    private val listener: ConfirmationDialogFragmentListener
        get() = activity as? ConfirmationDialogFragmentListener
            ?: targetFragment as? ConfirmationDialogFragmentListener
            ?: error("Missing ConfirmationDialogFragmentListener")

    fun setEntryEdge(edge: NativeSheetEdge) {
        requireArguments().putString(ARG_ENTRY_EDGE, edge.name)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val edgeName = args.getString(ARG_ENTRY_EDGE)
        val edge = NativeSheetEdge.entries.find { it.name == edgeName } ?: NativeSheetEdge.BOTTOM
        viewDestroyed = false
        decisionDelivered = false
        lateinit var owner: NativeLegacyDialogSheet
        owner = NativeLegacyDialogSheet.confirmation(
            requireActivity(),
            args.getString(ARG_TITLE),
            args.getString(ARG_MESSAGE),
            args.getString(ARG_CONFIRM_TEXT),
            requireNotNull(args.getString(ARG_CANCEL_TEXT)) { "Set at least cancelText!" },
            destructive = args.getBoolean(ARG_DESTRUCTIVE),
            onButton = { which ->
                if (sheet === owner) {
                    val dialog = owner.dialog
                    onClick(dialog, which)
                    dialog.dismiss()
                }
            },
            onCancel = {
                if (sheet === owner) {
                    val dialog = owner.dialog
                    onCancel(dialog)
                    dialog.dismiss()
                }
            },
            entryEdge = edge,
        )
        sheet = owner
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        sheet?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    override fun onDestroyView() {
        viewDestroyed = true
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    override fun onClick(dialog: DialogInterface?, which: Int) {
        if (viewDestroyed || decisionDelivered) return
        val positive = when (which) {
            DialogInterface.BUTTON_POSITIVE -> true
            DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL -> false
            else -> return
        }
        decisionDelivered = true
        val args = requireArguments()
        val id = args.getInt(ARG_DIALOG_ID)
        if (positive) listener.doPositiveClick(id, args) else listener.doNegativeClick(id, args)
    }

    override fun onCancel(dialog: DialogInterface) {
        if (viewDestroyed || decisionDelivered) return
        decisionDelivered = true
        super.onCancel(dialog)
        val args = requireArguments()
        listener.dialogCancelled(args.getInt(ARG_DIALOG_ID), args)
    }

    companion object {
        private const val ARG_DIALOG_ID = "dialog_id"
        private const val ARG_ENTRY_EDGE = "entry_edge"
        private const val ARG_TITLE = "title"
        private const val ARG_MESSAGE = "message"
        private const val ARG_DESTRUCTIVE = "destructive"
        private const val ARG_CONFIRM_TEXT = "confirm"
        private const val ARG_CANCEL_TEXT = "cancel"

        @JvmStatic
        fun newInstance(dialogId: Int, title: String?, message: String?, confirmText: String?, cancelText: String) =
            ConfirmationDialogFragment().apply {
                arguments = Bundle().apply {
                    putInt(ARG_DIALOG_ID, dialogId)
                    putString(ARG_TITLE, title)
                    putString(ARG_MESSAGE, message)
                    putString(ARG_CONFIRM_TEXT, confirmText)
                    putString(ARG_CANCEL_TEXT, cancelText)
                }
            }

        @JvmStatic
        fun newInstance(dialogId: Int, title: String?, message: String?, cancelText: String) =
            newInstance(dialogId, title, message, null, cancelText)

        @JvmStatic
        fun newDestructiveInstance(dialogId: Int, title: String?, message: String?, confirmText: String?, cancelText: String) =
            newInstance(dialogId, title, message, confirmText, cancelText).apply {
                requireArguments().putBoolean(ARG_DESTRUCTIVE, true)
            }
    }
}
