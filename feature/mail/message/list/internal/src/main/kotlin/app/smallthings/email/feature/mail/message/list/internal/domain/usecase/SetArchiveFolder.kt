package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import android.database.sqlite.SQLiteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import app.smallthings.email.backend.api.BackendStorageFactory
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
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
        return try {
            withContext(ioDispatcher) {
                if (accountManager.observeById(accountId).firstOrNull() == null) {
                    return@withContext Outcome.failure(SetAccountFolderOutcome.Error.AccountNotFound)
                }
                val backend = backendStorageFactory.createBackendStorage(accountId)
                backend.createFolderUpdater().use { updater ->
                    updater.changeFolder(
                        folderServerId = folder.serverId,
                        name = folder.name,
                        type = LegacyFolderType.ARCHIVE,
                    )
                }
                // The backend refreshes automatic folders on close. Commit the user's manual choice last.
                specialFolderUpdaterFactory.create(accountId).setSpecialFolderAndAwait(
                    type = FolderType.ARCHIVE,
                    folderId = folder.id,
                    selection = SpecialFolderSelection.MANUAL,
                )
                Outcome.success(SetAccountFolderOutcome.Success)
            }
        } catch (e: Exception) {
            when (e) {
                is CancellationException -> throw e
                is LegacyAccountNotFoundException -> Outcome.failure(SetAccountFolderOutcome.Error.AccountNotFound)
                is MessagingException, is SQLiteException, is IllegalStateException ->
                    Outcome.failure(SetAccountFolderOutcome.Error.UnhandledError(throwable = e))
                else -> throw e
            }
        }
    }
}
