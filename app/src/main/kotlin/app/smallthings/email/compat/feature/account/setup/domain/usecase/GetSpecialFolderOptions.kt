package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.ServerOperation
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GetSpecialFolderOptions(
    private val folderFetcher: FolderFetcher,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UseCase.GetSpecialFolderOptions {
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
            val automatic = FolderRoleBackend.preview(remoteFolders) { it.type }
            val options = remoteFolders.map { folder ->
                if (folder.type == FolderType.REGULAR) {
                    SpecialFolderOption.Regular(folder)
                } else {
                    SpecialFolderOption.Special(remoteFolder = folder)
                }
            }
            fun choices(role: FolderType): List<SpecialFolderOption> {
                val suggested = automatic[role]?.let { folder ->
                    SpecialFolderOption.Special(isAutomatic = true, remoteFolder = folder)
                } ?: SpecialFolderOption.None(isAutomatic = true)
                return listOf(suggested, SpecialFolderOption.None()) + options
            }
            SpecialFolderOptions(
                automaticSelectionComplete = FolderRoleBackend.selectable.all { automatic[it] != null },
                archiveSpecialFolderOptions = choices(FolderType.ARCHIVE),
                draftsSpecialFolderOptions = choices(FolderType.DRAFTS),
                sentSpecialFolderOptions = choices(FolderType.SENT),
                spamSpecialFolderOptions = choices(FolderType.SPAM),
                trashSpecialFolderOptions = choices(FolderType.TRASH),
            )
        }
    }

    private fun superseded() = FolderFetcherException(IOException("Account setup changed; retry fetching folders"))
}
