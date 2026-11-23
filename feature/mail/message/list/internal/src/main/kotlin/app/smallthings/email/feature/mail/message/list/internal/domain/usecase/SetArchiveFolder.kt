package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import app.smallthings.email.backend.api.BackendStorageFactory
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import app.smallthings.email.legacy.mail.FolderType as LegacyFolderType

internal class SetArchiveFolder(
    private val accountManager: LegacyAccountManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val specialFolderUpdaterFactory: SpecialFolderUpdater.Factory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DomainContract.UseCase.SetArchiveFolder {
    override suspend fun invoke(
        accountId: AccountId,
        folder: RemoteFolder,
    ): Outcome<SetAccountFolderOutcome.Success, SetAccountFolderOutcome.Error> {
        withContext(ioDispatcher) {
            accountManager.observeById(accountId).firstOrNull()
        } ?: return Outcome.Failure(SetAccountFolderOutcome.Error.AccountNotFound)

        val backend = backendStorageFactory.createBackendStorage(accountId)
        val specialFolderUpdater = specialFolderUpdaterFactory.create(accountId)
        return try {
            withContext(ioDispatcher) {
                backend
                    .createFolderUpdater()
                    .use { updater ->
                        updater.changeFolder(
                            folderServerId = folder.serverId,
                            name = folder.name,
                            type = LegacyFolderType.ARCHIVE,
                        )
                        specialFolderUpdater.setSpecialFolder(
                            type = FolderType.ARCHIVE,
                            folderId = folder.id,
                            selection = SpecialFolderSelection.MANUAL,
                        )
                        // The special folder updater saves the account; saving the copy read above would undo that
                        specialFolderUpdater.updateSpecialFolders()

                        Outcome.success(SetAccountFolderOutcome.Success)
                    }
            }
        } catch (e: MessagingException) {
            Outcome.Failure(SetAccountFolderOutcome.Error.UnhandledError(throwable = e))
        }
    }
}
