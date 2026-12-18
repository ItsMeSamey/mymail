package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import androidx.lifecycle.viewModelScope
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import net.thunderbird.components.core.outcome.handleAsync
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Effect
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.ViewModel

private const val TAG = "SetupArchiveFolderDialogViewModel"

internal const val DISMISS = 1
internal const val TOGGLE = 2
internal const val NEXT = 4
internal const val PICK = 8
internal const val SAVE = 16
internal const val CREATE = 32

// One native projection per state, never per folder or draw. Preserve RemoteFolder
// equality (including server ID/name/type), not just the database ID.
internal fun State.archiveActions(checkSelection: Boolean = true): Int = when (this) {
    is State.Closed -> 0
    is State.EmailCantBeArchived -> FolderRoleBackend.archiveSetup(1, 0)
    is State.ChooseArchiveFolder -> FolderRoleBackend.archiveSetup(
        2, (if (isLoadingFolders) 1 else 0) or (if (isSaving) 2 else 0) or
            (if (lookupFailure != null) 4 else 0) or
            (if (checkSelection && selectedFolder != null && selectedFolder in folders) 8 else 0),
    )
    is State.CreateArchiveFolder -> FolderRoleBackend.archiveSetup(3, progress)
}

internal class SetupArchiveFolderDialogViewModel(
    private val accountId: AccountId,
    private val logger: Logger,
    private val getAccountFolders: DomainContract.UseCase.GetAccountFolders,
    private val createArchiveFolder: DomainContract.UseCase.CreateArchiveFolder,
    private val setArchiveFolder: DomainContract.UseCase.SetArchiveFolder,
    private val resourceManager: StringsResourceManager,
    private val generalSettingsManager: GeneralSettingsManager,
) : ViewModel(
    initialState = if (generalSettingsManager.getConfig().display.miscSettings.shouldShowSetupArchiveFolderDialog) {
        State.EmailCantBeArchived()
    } else {
        State.Closed(isDoNotShowDialogAgainChecked = true)
    },
) {

    private var dismissalRequested = false

    // All events and completions run on the ViewModel's main dispatcher. An
    // exact state instance is a one-shot ticket in this account-bound model.
    private fun owns(owner: State) = !dismissalRequested && state.value === owner

    private fun commit(owner: State, next: State): Boolean {
        updateState { current -> if (!dismissalRequested && current === owner) next else current }
        // A synchronous collector may already have advanced the model.
        return owns(next)
    }

    private fun complete(owner: State) {
        if (commit(owner, State.Closed())) emitEffect(Effect.DismissDialog)
    }

    override fun onCleared() {
        dismissalRequested = true
        super.onCleared()
    }

    override fun event(event: Event) {
        if (dismissalRequested) return
        val owner = state.value
        val actions = owner.archiveActions(checkSelection = event == Event.OnDoneClicked)
        when (event) {
            Event.MoveNext -> if (actions and NEXT != 0) {
                if (owner is State.EmailCantBeArchived) lookup(owner)
                else commit(owner, State.CreateArchiveFolder(folderName = ""))
            }
            Event.OnDoneClicked -> if (actions and SAVE != 0) save(owner as State.ChooseArchiveFolder)
            Event.OnDismissClicked -> if (actions and DISMISS != 0 && owns(owner)) onDismissClicked(owner)
            is Event.OnDoNotShowDialogAgainChanged -> if (actions and TOGGLE != 0) {
                commit(owner, (owner as State.EmailCantBeArchived).copy(isDoNotShowDialogAgainChecked = event.isChecked))
            }
            is Event.OnCreateFolderClicked -> if (actions and CREATE != 0) {
                create(owner as State.CreateArchiveFolder, event.newFolderName)
            }
            is Event.OnFolderSelected -> if (actions and PICK != 0 && owner is State.ChooseArchiveFolder &&
                event.folder in owner.folders
            ) {
                commit(owner, owner.copy(selectedFolder = event.folder, errorMessage = null))
            }
        }
    }

    private fun lookup(owner: State) {
        val loading = State.ChooseArchiveFolder(isLoadingFolders = true)
        if (!commit(owner, loading)) return

        fun finishLoading(result: State.ChooseArchiveFolder) {
            commit(loading, result)
        }
        viewModelScope.launch {
            if (!owns(loading)) return@launch
            getAccountFolders(accountId = accountId).handle(
                onSuccess = { folders ->
                    finishLoading(State.ChooseArchiveFolder(isLoadingFolders = false, folders = folders))
                },
                onFailure = { error ->
                    finishLoading(
                        State.ChooseArchiveFolder(
                            isLoadingFolders = false,
                            lookupFailure = State.ChooseArchiveFolder.LookupFailure(
                                error.exception.message?.takeIf(String::isNotBlank),
                            ),
                        ),
                    )
                },
            )
        }
    }

    private fun save(state: State.ChooseArchiveFolder) {
        val selectedFolder = state.selectedFolder ?: return
        val saving = state.copy(isSaving = true, errorMessage = null, attempt = state.attempt + 1)
        if (!commit(state, saving)) return
        viewModelScope.launch {
            if (!owns(saving)) return@launch
            val result = setArchiveFolder(accountId = accountId, folder = selectedFolder)
            if (!owns(saving)) return@launch
            result.handle(
                onSuccess = {
                    complete(saving)
                },
                onFailure = { error ->
                    val message = when (error) {
                        SetAccountFolderOutcome.Error.AccountNotFound -> resourceManager.stringResource(
                            R.string.setup_archive_folder_account_unavailable,
                        )
                        is SetAccountFolderOutcome.Error.UnhandledError -> resourceManager.stringResource(
                            R.string.setup_archive_folder_unhandled_error, error.throwable.message,
                        )
                    }
                    commit(saving, saving.copy(isSaving = false, errorMessage = message))
                },
            )
        }
    }

    private fun onDismissClicked(owner: State) {
        dismissalRequested = true
        viewModelScope.launch {
            generalSettingsManager.update { settings ->
                settings.copy(
                    display = settings.display.copy(
                        miscSettings = settings.display.miscSettings.copy(
                            shouldShowSetupArchiveFolderDialog = !owner.isDoNotShowDialogAgainChecked,
                        ),
                    ),
                )
            }
            if (isActive && state.value === owner) {
                updateState { State.Closed() }
                emitEffect(Effect.DismissDialog)
            }
        }
    }

    private fun create(owner: State.CreateArchiveFolder, name: String) {
        var expected = owner.copy(
            folderName = name,
            syncingMessage = resourceManager.stringResource(R.string.setup_archive_folder_create_archive_folder_syncing),
            errorMessage = null, attempt = owner.attempt + 1, progress = 1,
        )
        if (!commit(owner, expected)) return
        viewModelScope.launch {
            if (!owns(expected)) return@launch
            fun fail(message: () -> String) {
                if (isActive && owns(expected) && FolderRoleBackend.archiveSetup(3, expected.progress, 6) == 0) {
                    commit(expected, expected.copy(syncingMessage = null, errorMessage = message(), progress = 0))
                }
            }
            createArchiveFolder(accountId = accountId, folderName = name).collect { outcome ->
                if (!owns(expected)) return@collect
                outcome.handleAsync(
                    onSuccess = success@{ event ->
                        val signal = when (event) {
                            CreateArchiveFolderOutcome.Success.LocalFolderCreated -> 2
                            is CreateArchiveFolderOutcome.Success.SyncStarted -> 3
                            CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders -> 4
                            CreateArchiveFolderOutcome.Success.Created -> 5
                        }
                        val step = FolderRoleBackend.archiveSetup(3, expected.progress, signal)
                        val label = when (step) {
                            2 -> R.string.setup_archive_folder_create_archive_folder_local_folder_created
                            3 -> R.string.setup_archive_folder_create_archive_folder_creating_folder_email_provider
                            4 -> R.string.setup_archive_folder_create_archive_folder_updating_special_folder_rules
                            5 -> R.string.setup_archive_folder_create_archive_folder_remote_folder_created
                            else -> return@success
                        }
                        val next = expected.copy(syncingMessage = resourceManager.stringResource(label), progress = step)
                        if (!commit(expected, next)) return@success
                        expected = next
                        when (event) {
                            CreateArchiveFolderOutcome.Success.LocalFolderCreated -> logger.debug(TAG) { "Folder created" }
                            is CreateArchiveFolderOutcome.Success.SyncStarted -> logger.debug(TAG) { "Started sync for ${event.serverId}" }
                            CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders -> Unit
                            CreateArchiveFolderOutcome.Success.Created -> {
                                delay(100.milliseconds)
                                if (owns(next) && FolderRoleBackend.archiveSetup(3, next.progress, 7) == 7) {
                                    complete(next)
                                    logger.debug(TAG) { "Sync finished" }
                                }
                            }
                        }
                    },
                    onFailure = { error -> fail { errorMessage(error) } },
                )
            }
            // A normally exhausted flow is not proof of success. Never publish
            // from cancellation/finally, or retry a potentially partial write.
            fail { resourceManager.stringResource(R.string.account_setup_error_unknown) }
        }
    }

    private fun errorMessage(error: CreateArchiveFolderOutcome.Error): String =
        when (error) {
            CreateArchiveFolderOutcome.Error.AccountNotFound ->
                resourceManager.stringResource(
                    R.string.setup_archive_folder_create_archive_folder_account_not_found,
                    accountId,
                ).also {
                    logger.error(TAG) { it }
                }

            is CreateArchiveFolderOutcome.Error.SyncError.Failed ->
                resourceManager.stringResource(
                    R.string.setup_archive_folder_create_archive_folder_failed_sync_folder,
                    error.serverId,
                    error.message,
                ).also {
                    logger.error(
                        tag = TAG,
                        throwable = error.exception,
                        message = { it },
                    )
                }

            is CreateArchiveFolderOutcome.Error.UnhandledError -> resourceManager.stringResource(
                R.string.setup_archive_folder_unhandled_error,
                error.throwable.message,
            ).also {
                logger.error(tag = TAG, throwable = error.throwable, message = { it })
            }

            is CreateArchiveFolderOutcome.Error.InvalidFolderName -> when {
                error.folderName.isBlank() -> resourceManager.stringResource(
                    R.string.setup_archive_folder_create_archive_folder_error_folder_name_blank,
                )

                else -> resourceManager.stringResource(
                    R.string.setup_archive_folder_create_archive_folder_invalid_folder_name,
                    error.folderName,
                )
            }

            is CreateArchiveFolderOutcome.Error.LocalFolderCreationError -> resourceManager.stringResource(
                R.string.setup_archive_folder_create_archive_folder_failed_create_local_folder,
                error.folderName,
            )
        }
}
