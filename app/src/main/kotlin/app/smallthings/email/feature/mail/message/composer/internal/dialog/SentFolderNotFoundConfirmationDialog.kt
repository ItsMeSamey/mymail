package app.smallthings.email.feature.mail.message.composer.internal.dialog

import android.app.Activity
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.dialog.SheetIconAction
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner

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
