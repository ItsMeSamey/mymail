package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.createFolder
import app.smallthings.email.legacy.backend.api.updateFolders
import app.smallthings.email.legacy.mail.folders.FolderServerId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.legacy.mail.FolderType as LegacyFolderType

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
    ): Flow<Outcome<CreateArchiveFolderOutcome.Success, CreateArchiveFolderOutcome.Error>> = flow {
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
            type = LegacyFolderType.ARCHIVE,
        )

        try {
            val folderId = withContext(ioDispatcher) {
                backendStorage.updateFolders {
                    createFolder(folderInfo)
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
                    .create(folderServerId = serverId, mustCreate = false, folderType = LegacyFolderType.ARCHIVE)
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
        } catch (e: MessagingException) {
            emit(Outcome.failure(CreateArchiveFolderOutcome.Error.UnhandledError(throwable = e)))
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
            specialFolderUpdater.setSpecialFolder(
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
