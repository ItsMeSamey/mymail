package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import androidx.lifecycle.viewModelScope
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import net.thunderbird.components.core.outcome.handleAsync
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.message.list.domain.CreateArchiveFolderOutcome
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.SetAccountFolderOutcome
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Effect
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.ViewModel

private const val TAG = "SetupArchiveFolderDialogViewModel"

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

    override fun event(event: Event) {
        if (dismissalRequested) return
        when (event) {
            Event.MoveNext -> onNext(state = state.value)
            Event.OnDoneClicked -> onDoneClicked(state = state.value)
            Event.OnDismissClicked -> onDismissClicked()
            is Event.OnDoNotShowDialogAgainChanged -> onDoNotShowDialogAgainChanged(isChecked = event.isChecked)
            is Event.OnCreateFolderClicked -> onCreateFolderClicked(newFolderName = event.newFolderName)
            is Event.OnFolderSelected -> onFolderSelected(folder = event.folder)
        }
    }

    private fun onNext(state: State) {
        when (state) {
            is State.ChooseArchiveFolder -> if (!state.isSaving) {
                updateState { State.CreateArchiveFolder(folderName = "") }
            }

            is State.EmailCantBeArchived -> {
                val loading = State.ChooseArchiveFolder(isLoadingFolders = true)
                updateState { loading }

                fun finishLoading(result: State.ChooseArchiveFolder) {
                    updateState { current -> if (current === loading) result else current }
                }
                viewModelScope.launch {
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

            else -> error("The '$state' state doesn't support the MoveNext event")
        }
    }

    private fun onDoneClicked(state: State) {
        if (state !is State.ChooseArchiveFolder || state.isSaving || state.isLoadingFolders) return
        val selectedFolder = state.selectedFolder ?: return
        val saving = state.copy(isSaving = true, errorMessage = null)
        updateState { saving }
        viewModelScope.launch {
            val result = setArchiveFolder(accountId = accountId, folder = selectedFolder)
            if (dismissalRequested || this@SetupArchiveFolderDialogViewModel.state.value !== saving) return@launch
            result.handle(
                onSuccess = {
                    updateState { State.Closed() }
                    emitEffect(Effect.DismissDialog)
                },
                onFailure = { error ->
                    val message = when (error) {
                        SetAccountFolderOutcome.Error.AccountNotFound -> resourceManager.stringResource(
                            R.string.setup_archive_folder_set_archive_error_account_not_found, accountId,
                        )
                        is SetAccountFolderOutcome.Error.UnhandledError -> resourceManager.stringResource(
                            R.string.setup_archive_folder_unhandled_error, error.throwable.message,
                        )
                    }
                    updateState { saving.copy(isSaving = false, errorMessage = message) }
                },
            )
        }
    }

    private fun onDismissClicked() {
        dismissalRequested = true
        viewModelScope.launch {
            generalSettingsManager.update { settings ->
                settings.copy(
                    display = settings.display.copy(
                        miscSettings = settings.display.miscSettings.copy(
                            shouldShowSetupArchiveFolderDialog = state.value.isDoNotShowDialogAgainChecked.not(),
                        ),
                    ),
                )
            }
            updateState { State.Closed() }

            emitEffect(Effect.DismissDialog)
        }
    }

    private fun onDoNotShowDialogAgainChanged(isChecked: Boolean) {
        updateState { state ->
            when (state) {
                is State.EmailCantBeArchived -> state.copy(
                    isDoNotShowDialogAgainChecked = isChecked,
                )

                else -> state
            }
        }
    }

    private fun onCreateFolderClicked(newFolderName: String) {
        updateState { state ->
            when (state) {
                is State.CreateArchiveFolder -> state.copy(
                    folderName = newFolderName,
                    syncingMessage = resourceManager.stringResource(
                        R.string.setup_archive_folder_create_archive_folder_syncing,
                    ),
                    errorMessage = null,
                )

                else -> state
            }
        }

        createArchiveFolder(accountId = accountId, folderName = newFolderName)
            .onEach { outcome ->
                outcome.handleAsync(
                    onSuccess = ::onCreateArchiveFolderSuccess,
                    onFailure = ::onCreateArchiveFolderError,
                )
            }
            .launchIn(viewModelScope)
    }

    private suspend fun onCreateArchiveFolderSuccess(event: CreateArchiveFolderOutcome.Success) {
        when (event) {
            CreateArchiveFolderOutcome.Success.LocalFolderCreated -> {
                updateState { state ->
                    when (state) {
                        is State.CreateArchiveFolder -> state.copy(
                            syncingMessage = resourceManager.stringResource(
                                R.string.setup_archive_folder_create_archive_folder_local_folder_created,
                            ),
                        )

                        else -> state
                    }
                }
                logger.debug(TAG) { "Folder created" }
            }

            CreateArchiveFolderOutcome.Success.Created -> {
                updateState { state ->
                    when (state) {
                        is State.CreateArchiveFolder -> state.copy(
                            syncingMessage = resourceManager.stringResource(
                                R.string.setup_archive_folder_create_archive_folder_remote_folder_created,
                            ),
                        )

                        else -> state
                    }
                }
                delay(100.milliseconds)
                updateState { State.Closed() }
                emitEffect(Effect.DismissDialog)
                logger.debug(TAG) { "Sync finished" }
            }

            is CreateArchiveFolderOutcome.Success.SyncStarted -> {
                updateState { state ->
                    when (state) {
                        is State.CreateArchiveFolder -> state.copy(
                            syncingMessage = resourceManager.stringResource(
                                R.string.setup_archive_folder_create_archive_folder_creating_folder_email_provider,
                            ),
                        )

                        else -> state
                    }
                }
                logger.debug(TAG) { "Started sync for ${event.serverId}" }
            }

            CreateArchiveFolderOutcome.Success.UpdatingSpecialFolders ->
                updateState { state ->
                    when (state) {
                        is State.CreateArchiveFolder -> state.copy(
                            syncingMessage = resourceManager.stringResource(
                                R.string.setup_archive_folder_create_archive_folder_updating_special_folder_rules,
                            ),
                        )

                        else -> state
                    }
                }
        }
    }

    private fun onCreateArchiveFolderError(error: CreateArchiveFolderOutcome.Error) {
        val errorMessage = when (error) {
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

        updateState { state ->
            when (state) {
                is State.CreateArchiveFolder -> state.copy(
                    errorMessage = errorMessage,
                    syncingMessage = null,
                )

                else -> state
            }
        }
    }

    private fun onFolderSelected(folder: RemoteFolder) {
        updateState { state ->
            when (state) {
                is State.ChooseArchiveFolder -> if (!state.isSaving && !state.isLoadingFolders && folder in state.folders) {
                    state.copy(selectedFolder = folder, errorMessage = null)
                } else state
                else -> state
            }
        }
    }
}
