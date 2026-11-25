package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.ServerOperation
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GetSpecialFolderOptions(
    private val folderFetcher: FolderFetcher,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UseCase.GetSpecialFolderOptions {
    override suspend fun invoke(): SpecialFolderOptions {
        val account = accountStateRepository.getState()
        val operation = accountStateRepository.bindServerOperation(account) ?: throw superseded()
        return loadFor(account, operation)
    }

    override suspend fun loadFor(accountState: AccountState, operation: ServerOperation): SpecialFolderOptions {
        val incoming = accountState.incomingServerSettings ?: error("No incoming server settings available")
        val serverSettings = incoming.copy(extra = incoming.extra.toMap())
        return withContext(coroutineDispatcher) {
            if (!operation.isCurrent()) throw superseded()
            val remoteFolders = folderFetcher.getFolders(serverSettings, operation)
                .sortedWith(
                    compareByDescending<RemoteFolder> { it.type == FolderType.INBOX }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName },
                )

            if (!operation.isCurrent()) throw superseded()
            SpecialFolderOptions(
                archiveSpecialFolderOptions = mapByFolderType(FolderType.ARCHIVE, remoteFolders),
                draftsSpecialFolderOptions = mapByFolderType(FolderType.DRAFTS, remoteFolders),
                sentSpecialFolderOptions = mapByFolderType(FolderType.SENT, remoteFolders),
                spamSpecialFolderOptions = mapByFolderType(FolderType.SPAM, remoteFolders),
                trashSpecialFolderOptions = mapByFolderType(FolderType.TRASH, remoteFolders),
            )
        }
    }

    private fun superseded() = FolderFetcherException(IOException("Account setup changed; retry fetching folders"))

    private fun mapByFolderType(
        folderType: FolderType,
        remoteFolders: List<RemoteFolder>,
    ): List<SpecialFolderOption> {
        val automaticFolder = selectAutomaticFolderByType(folderType, remoteFolders)
        val folders = remoteFolders.map { remoteFolder ->
            getFolderByType(remoteFolder)
        }

        return (listOf(automaticFolder, SpecialFolderOption.None()) + folders)
    }

    // This uses the same implementation as the SpecialFolderSelectionStrategy. In case the implementation of the
    // SpecialFolderSelectionStrategy changes, this use case should be updated accordingly.
    private fun selectAutomaticFolderByType(
        folderType: FolderType,
        remoteFolders: List<RemoteFolder>,
    ): SpecialFolderOption = remoteFolders.firstOrNull { folder -> folder.type == folderType }
        ?.let {
            getFolderByType(
                remoteFolder = it,
                isAutomatic = true,
            )
        } ?: SpecialFolderOption.None(isAutomatic = true)

    private fun getFolderByType(
        remoteFolder: RemoteFolder,
        isAutomatic: Boolean = false,
    ): SpecialFolderOption {
        return when (remoteFolder.type) {
            FolderType.INBOX,
            FolderType.OUTBOX,
            FolderType.ARCHIVE,
            FolderType.DRAFTS,
            FolderType.SENT,
            FolderType.SPAM,
            FolderType.TRASH,
            -> SpecialFolderOption.Special(isAutomatic, remoteFolder)

            FolderType.REGULAR -> SpecialFolderOption.Regular(remoteFolder)
        }
    }
}
