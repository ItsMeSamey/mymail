package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.ProviderRole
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
            val automatic = FolderRoleBackend.preview(remoteFolders) { ProviderRole.from(it.type) }
            val options = remoteFolders.map { getFolderByType(it) }
            fun choices(role: ProviderRole): List<SpecialFolderOption> {
                val suggested = automatic[role.type]?.let { getFolderByType(it, isAutomatic = true) }
                    ?: SpecialFolderOption.None(isAutomatic = true)
                return listOf(suggested, SpecialFolderOption.None()) + options
            }
            SpecialFolderOptions(
                archiveSpecialFolderOptions = choices(ProviderRole.Archive),
                draftsSpecialFolderOptions = choices(ProviderRole.Drafts),
                sentSpecialFolderOptions = choices(ProviderRole.Sent),
                spamSpecialFolderOptions = choices(ProviderRole.Spam),
                trashSpecialFolderOptions = choices(ProviderRole.Trash),
            )
        }
    }

    private fun superseded() = FolderFetcherException(IOException("Account setup changed; retry fetching folders"))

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
