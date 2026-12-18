package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import android.database.sqlite.SQLiteException
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.createFolder
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import app.smallthings.email.feature.mail.message.list.domain.DomainContract

internal class CreateArchiveFolder(
    private val accountManager: LegacyAccountManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val remoteFolderCreatorFactory: RemoteFolderCreator.Factory,
    private val specialFolderUpdaterFactory: SpecialFolderUpdater.Factory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DomainContract.UseCase.CreateArchiveFolder {
    override fun invoke(
        accountId: AccountId,
        folderName: String,
    ): Flow<Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>> = flow<
        Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>,
    > {
        if (folderName.isBlank()) {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.InvalidFolderName(folderName = folderName)))
            return@flow
        }

        withContext(ioDispatcher) {
            accountManager.observeById(accountId).firstOrNull()
        } ?: run {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.AccountNotFound))
            return@flow
        }

        val backendStorage = backendStorageFactory.createBackendStorage(accountId)
        val folderInfo = FolderInfo(
            serverId = folderName,
            name = folderName,
            type = FolderType.ARCHIVE,
        )

        val folderId = withContext(ioDispatcher) {
            backendStorage.updateFolders {
                existingArchiveId(folderInfo.serverId) ?: createFolder(folderInfo)
            }
        }

        if (folderId == null) {
            emit(
                Outcome.failure(
                    CreateArchiveFolderOutcome.Error.LocalFolderCreationError(folderName = folderName),
                ),
            )
        } else {
            emit(Outcome.success(CreateArchiveFolderOutcome.Success.LocalFolderCreated))
            val serverId = FolderServerId(folderInfo.serverId)
            emit(Outcome.success(CreateArchiveFolderOutcome.Success.SyncStarted(serverId = serverId)))
            val remoteFolderCreator = withContext(ioDispatcher) { remoteFolderCreatorFactory.create(accountId) }
            val outcome = remoteFolderCreator
                .create(folderServerId = serverId, mustCreate = false, folderType = FolderType.ARCHIVE)
            when (outcome) {
                is Outcome.Failure<RemoteFolderCreationOutcome.Error> -> emit(
                    Outcome.failure(
                        CreateArchiveFolderOutcome.Error.SyncError.Failed(
                            serverId = serverId,
                            message = outcome.error.toString(),
                            exception = null,
                        ),
                    ),
                )

                is Outcome.Success<RemoteFolderCreationOutcome.Success> -> handleRemoteFolderCreationSuccess(
                    localFolderId = folderId,
                    accountId = accountId,
                    emit = ::emit,
                )
            }
        }
    }.catch { cause ->
        when (cause) {
            is CancellationException -> throw cause
            is LegacyAccountNotFoundException -> emit(Outcome.failure(CreateArchiveFolderOutcome.Error.AccountNotFound))
            is MessagingException, is SQLiteException, is IllegalStateException ->
                emit(Outcome.failure(CreateArchiveFolderOutcome.Error.UnhandledError(throwable = cause)))
            else -> throw cause
        }
    }

    private suspend fun handleRemoteFolderCreationSuccess(
        localFolderId: Long,
        accountId: AccountId,
        emit: suspend (Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>) -> Unit,
    ) {
        val specialFolderUpdater = specialFolderUpdaterFactory.create(accountId)
        emit(Outcome.success(CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders))
        withContext(ioDispatcher) {
            specialFolderUpdater.setSpecialFolderAndAwait(
                type = FolderType.ARCHIVE,
                folderId = localFolderId,
                selection = SpecialFolderSelection.MANUAL,
            )
            // The special folder updater saves the account; saving the copy read earlier would undo that
            specialFolderUpdater.updateSpecialFolders()
        }
        emit(Outcome.success(CreateArchiveFolderOutcome.Success.Created))
    }
}
