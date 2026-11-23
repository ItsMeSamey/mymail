package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.folders.FolderServerId
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import net.thunderbird.components.core.outcome.Outcome

/**
 * A [RemoteFolderCreator] that does nothing and always returns [RemoteFolderCreationOutcome.Success.AlreadyExists].
 */
object NoOpRemoteFolderCreator : RemoteFolderCreator {
    override suspend fun create(
        folderServerId: FolderServerId,
        mustCreate: Boolean,
        folderType: FolderType,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> {
        return Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
    }
}
