package app.smallthings.email.feature.mail.message.composer.internal.dialog

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.dialog.SheetIconAction
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.ACCOUNT_UUID_ARG
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.RESULT_CODE_ASSIGN_SENT_FOLDER_REQUEST_KEY
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory.Companion.RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY

/** The fragment keeps the account and result keys. Explicit decisions are delivered before closing. */
internal class SentFolderNotFoundConfirmationDialog(
    activity: Activity,
    onAssignSentFolderClick: () -> Unit,
    onSendAndDeleteClick: () -> Unit,
    onDismiss: () -> Unit,
) : AutoCloseable {
    private val context = activity
    private val owner = PortableDialogWindow(context, activity.window,
        context.getString(R.string.sent_folder_not_found_dialog_title),
        context.getString(R.string.sent_folder_not_found_dialog_supporting_text),
        context.getString(R.string.sent_folder_not_found_dialog_cancel_action),
        context.getString(R.string.sent_folder_not_found_dialog_send_and_delete_action),
        AppCompatR.attr.isLightTheme, destructive = SheetDecision.PRIMARY,
        takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        iconAction = SheetIconAction(context.getString(R.string.sent_folder_not_found_dialog_assign_folder_action),
            requireNotNull(context.getDrawable(R.drawable.ic_sent_folder)), onAssignSentFolderClick),
        immediateChoices = true,
        supportingLabel = { labelContext ->
            MailParagraph(labelContext, MailParagraphRole.BODY_MEDIUM, labelContext.mailParagraphColors().onSurfaceVariant)
        },
    ) { decision ->
        if (decision == SheetDecision.PRIMARY) onSendAndDeleteClick() else onDismiss()
    }
    val dialog get() = owner.dialog
    fun setOwnerResumed(resumed: Boolean) = owner.setOwnerResumed(resumed)
    fun rebindEnvironment() = owner.rebindEnvironment()
    override fun close() = owner.close()
}

internal class SentFolderNotFoundConfirmationDialogFragment : DialogFragment() {
    private var content: SentFolderNotFoundConfirmationDialog? = null
    private var resultDelivered = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val accountUuid = requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG)) {
            "The $ACCOUNT_UUID_ARG argument is missing from the arguments bundle."
        }
        return SentFolderNotFoundConfirmationDialog(
            activity = requireActivity(),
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
