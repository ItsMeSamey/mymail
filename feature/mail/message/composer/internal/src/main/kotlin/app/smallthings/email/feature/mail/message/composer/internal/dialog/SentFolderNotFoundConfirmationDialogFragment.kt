package app.smallthings.email.feature.mail.message.composer.internal.dialog

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.ACCOUNT_UUID_ARG
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY

internal class SentFolderNotFoundConfirmationDialogFragment : DialogFragment() {
    private var content: SentFolderNotFoundConfirmationDialog? = null
    private var resultDelivered = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val accountUuid = requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG)) {
            "The $ACCOUNT_UUID_ARG argument is missing from the arguments bundle."
        }
        return SentFolderNotFoundConfirmationDialog(
            anchor = requireActivity().window.decorView,
            onAssignSentFolderClick = { complete(RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY, accountUuid) },
            onSendAndDeleteClick = { complete(RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY, accountUuid) },
            onDismiss = ::dismiss,
        ).also { content = it }.dialog
    }

    override fun onStart() {
        super.onStart()
        content?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        content?.setOwnerResumed(true)
    }

    override fun onPause() {
        content?.setOwnerResumed(false)
        super.onPause()
    }

    private fun complete(requestKey: String, accountUuid: String) {
        if (resultDelivered) return
        resultDelivered = true
        setFragmentResult(requestKey, Bundle().apply { putString(ACCOUNT_UUID_ARG, accountUuid) })
        dismiss()
    }

    override fun onDestroyView() {
        content?.close()
        content = null
        super.onDestroyView()
    }

    companion object Factory : SentFolderNotFoundConfirmationDialogFragmentFactory {
        private const val TAG = "SentFolderNotFoundConfirmationDialogFragment"
        override fun show(accountUuid: String, fragmentManager: FragmentManager) {
            SentFolderNotFoundConfirmationDialogFragment().apply {
                arguments = Bundle().apply { putString(ACCOUNT_UUID_ARG, accountUuid) }
                show(fragmentManager, TAG)
            }
        }
    }
}
