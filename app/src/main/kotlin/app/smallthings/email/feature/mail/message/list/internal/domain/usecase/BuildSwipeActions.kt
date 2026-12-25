package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import android.database.sqlite.SQLiteException
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.common.action.SwipePolicy
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.feature.mail.message.list.domain.AccountFolderError
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.map

internal class BuildSwipeActions(
    generalSettingsManager: GeneralSettingsManager,
    accountManager: LegacyAccountManager,
) : DomainContract.UseCase.BuildSwipeActions {
    private val swipeActions = generalSettingsManager.getConfigFlow()
        .combine(accountManager.observeAll()) { config, accounts ->
            val defaultSwipeActions = config.interaction.swipeActions
            val shouldShowSetupArchiveFolderDialog = config.display.miscSettings.shouldShowSetupArchiveFolderDialog
            val needsFolder = defaultSwipeActions.leftAction == SwipeAction.Archive ||
                defaultSwipeActions.rightAction == SwipeAction.Archive

            accounts.associate { account ->
                val pop3 = needsFolder && account.isIncomingServerPop3()
                account.id to SwipePolicy.bind(
                    defaultSwipeActions, pop3, needsFolder && !pop3 && account.hasArchiveFolder(),
                    shouldShowSetupArchiveFolderDialog,
                )
            }
        }

    override fun invoke(scope: CoroutineScope): StateFlow<Map<AccountId, SwipeActions>> =
        swipeActions.stateIn(scope, SharingStarted.Eagerly, emptyMap())
}

internal class GetAccountFolders(
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DomainContract.UseCase.GetAccountFolders {
    override suspend fun invoke(accountId: AccountId): Outcome<List<RemoteFolder>, AccountFolderError> =
        withContext(ioDispatcher) {
            remoteFolderQueryRepository
                .getAllByAccountId(accountId)
                .map(
                    transformSuccess = { remoteFolders ->
                        remoteFolders.filter { it.type == FolderType.REGULAR || it.type == FolderType.ARCHIVE }
                    },
                    transformFailure = { error, _ ->
                        AccountFolderError(
                            exception = when (error) {
                                is FolderError.FailedToQueryDatabase -> error.throwable
                                else -> MessagingException("Failed to get account folders. Folder error = $error")
                            },
                        )
                    },
                )
        }
}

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
                        type = FolderType.ARCHIVE,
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
