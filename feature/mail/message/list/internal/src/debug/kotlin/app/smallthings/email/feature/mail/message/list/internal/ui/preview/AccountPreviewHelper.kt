package app.smallthings.email.feature.mail.message.list.internal.ui.preview

import android.graphics.Color
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.message.list.ui.state.Account
import app.smallthings.email.feature.mail.message.list.ui.state.Folder

internal object AccountPreviewHelper {
    val account = Account(
        id = @OptIn(ExperimentalUuidApi::class) AccountId(Uuid.random()),
        color = Color.BLUE,
    )

    val secondAccount = Account(
        id = @OptIn(ExperimentalUuidApi::class) AccountId(Uuid.random()),
        color = Color.RED,
    )

    val inboxFolder = Folder(
        id = "folder-inbox",
        account = account,
        name = "Inbox",
        type = FolderType.INBOX,
    )

    val sentFolder = Folder(
        id = "folder-sent",
        account = account,
        name = "Sent",
        type = FolderType.SENT,
    )
}
