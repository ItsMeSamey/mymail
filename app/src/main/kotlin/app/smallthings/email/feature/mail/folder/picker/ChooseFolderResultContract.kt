package app.smallthings.email.legacy.ui.choosefolder

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity.Action
import app.smallthings.email.feature.account.AccountId

class ChooseFolderResultContract(
    private val action: Action,
) : ActivityResultContract<ChooseFolderResultContract.Input, ChooseFolderResultContract.Result?>() {

    override fun createIntent(context: Context, input: Input): Intent {
        return ChooseFolderActivity.buildLaunchIntent(
            context = context,
            action = action,
            accountId = input.accountId,
            currentFolderId = input.currentFolderId,
            scrollToFolderId = input.scrollToFolderId,
            messageReference = input.messageReference,
        )
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Result? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        val id = intent.getLongExtra(ChooseFolderActivity.RESULT_SELECTED_FOLDER_ID, -1L)
        if (id <= 0L) return null
        return Result(
            folderId = id,
            folderDisplayName = intent.getStringExtra(ChooseFolderActivity.RESULT_FOLDER_DISPLAY_NAME) ?: return null,
            messageReference = intent.getStringExtra(ChooseFolderActivity.RESULT_MESSAGE_REFERENCE),
        )
    }

    data class Input(
        val accountId: AccountId,
        val currentFolderId: Long? = null,
        val scrollToFolderId: Long? = null,
        val messageReference: MessageReference? = null,
        val requestId: String? = null,
    )

    data class Result(
        val folderId: Long,
        val folderDisplayName: String,
        val messageReference: String?,
    )
}

/** Associates a list picker's selection or cancellation with the selection that launched it. */
internal class ListFolderChoiceContract(action: Action) :
    ActivityResultContract<ChooseFolderResultContract.Input, ListFolderChoiceContract.Reply>() {
    private val folders = ChooseFolderResultContract(action)

    override fun createIntent(context: Context, input: ChooseFolderResultContract.Input): Intent =
        folders.createIntent(context, input).putExtra(REQUEST_ID, requireNotNull(input.requestId))

    override fun parseResult(resultCode: Int, intent: Intent?): Reply =
        Reply(intent?.getStringExtra(REQUEST_ID), folders.parseResult(resultCode, intent))

    data class Reply(val requestId: String?, val selection: ChooseFolderResultContract.Result?)

    companion object {
        const val REQUEST_ID = "listFolderRequestId"
    }
}
