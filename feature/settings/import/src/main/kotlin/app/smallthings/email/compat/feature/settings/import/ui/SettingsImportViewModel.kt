package app.smallthings.email.compat.feature.settings.import.ui

import android.content.ContentResolver
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.QrCodeSettingsReleaser
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import androidx.core.os.BundleCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.AccountActivator
import app.smallthings.email.legacy.helper.SingleLiveEvent
import app.smallthings.email.legacy.helper.measureRealtimeMillisWithResult
import app.smallthings.email.legacy.preferences.ImportContents
import app.smallthings.email.legacy.preferences.ImportResults
import app.smallthings.email.legacy.preferences.SettingsImporter
import app.smallthings.email.legacy.ui.base.bundle.getEnum
import app.smallthings.email.legacy.ui.base.bundle.putEnum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory

private typealias AccountUuid = String
private typealias AccountNumber = Int

private const val TAG = "SettingsImportViewModel"

internal class SettingsImportViewModel(
    private val contentResolver: ContentResolver,
    private val settingsImporter: SettingsImporter,
    private val accountActivator: AccountActivator,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: Logger,
    viewModelScope: CoroutineScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
    private val qrCodeSettingsReleaser: QrCodeSettingsReleaser? = null,
    private val qrHandoffCleanupScope: CoroutineScope = viewModelScope,
) : ViewModel(viewModelScope) {
    private val uiModelLiveData = MutableLiveData<SettingsImportUiModel>()
    private val actionLiveData = SingleLiveEvent<Action>()

    private var isInitialized = false
    private var action = SettingsImportAction.Overview
    private var wasActionHandled = false

    private val uiModel = SettingsImportUiModel()
    private var accountsMap: MutableMap<AccountNumber, AccountUuid> = mutableMapOf()
    private val accountStateMap: MutableMap<AccountNumber, AccountState> = mutableMapOf()
    private var contentUri: Uri? = null
    private var sourceOperation: Job? = null
    private var currentlyAuthorizingAccountUuid: String? = null

    private val containsGeneralSettings: Boolean
        get() = uiModel.settingsList.any { it is SettingsListItem.GeneralSettings }

    private val includeGeneralSettings: Boolean
        get() = uiModel.settingsList.first { it is SettingsListItem.GeneralSettings }.selected

    private val generalSettingsImportStatus
        get() = uiModel.settingsList.first { it is SettingsListItem.GeneralSettings }.importStatus

    private val selectedAccounts: Set<AccountUuid>
        get() {
            return uiModel.settingsList.asSequence()
                .filterIsInstance<SettingsListItem.Account>()
                .filter { it.selected }
                .map {
                    accountsMap[it.accountIndex] ?: error("Unknown account index: ${it.accountIndex}")
                }
                .toSet()
        }

    fun initialize(savedInstanceState: Bundle? = null) {
        if (isInitialized) return

        updateUiModel {
            showQrCodeAction()
        }

        isInitialized = true
        savedInstanceState?.let(::initializeFromSavedState)
    }

    fun getActionEvents(): LiveData<Action> = actionLiveData

    fun getUiModel(): LiveData<SettingsImportUiModel> {
        if (uiModelLiveData.value == null) {
            uiModelLiveData.value = uiModel
        }

        return uiModelLiveData
    }

    @Suppress("LongMethod")
    private fun initializeFromSavedState(savedInstanceState: Bundle) {
        wasActionHandled = true
        contentUri = BundleCompat.getParcelable(savedInstanceState, STATE_CONTENT_URI, Uri::class.java)
        // This fresh ViewModel cannot own the old process's asynchronous work. An interrupted
        // import may have written some accounts already, so only recover a usable screen.
        if (savedInstanceState.getBoolean(STATE_IMPORT_PROGRESS_VISIBLE)) {
            updateUiModel {
                showImportErrorText()
                statusText = StatusText.IMPORT_INTERRUPTED
            }
            return
        }
        if (savedInstanceState.getBoolean(STATE_LOADING_PROGRESS_VISIBLE)) {
            updateUiModel { showReadFailureText() }
            return
        }
        currentlyAuthorizingAccountUuid = savedInstanceState.getString(STATE_CURRENTLY_AUTHORIZING_ACCOUNT_UUID)

        updateUiModel {
            isSettingsListVisible = savedInstanceState.getBoolean(STATE_SETTINGS_LIST_VISIBLE)
            isSettingsListEnabled = savedInstanceState.getBoolean(STATE_SETTINGS_LIST_ENABLED)
            importButton = savedInstanceState.getEnum(STATE_IMPORT_BUTTON, ButtonState.DISABLED)
            closeButton = savedInstanceState.getEnum(STATE_CLOSE_BUTTON, ButtonState.DISABLED)
            closeButtonLabel = savedInstanceState.getEnum(STATE_CLOSE_BUTTON_LABEL, CloseButtonLabel.OK)
            isPickDocumentButtonVisible = savedInstanceState.getBoolean(STATE_PICK_DOCUMENT_BUTTON_VISIBLE)
            isPickDocumentButtonEnabled = savedInstanceState.getBoolean(STATE_PICK_DOCUMENT_BUTTON_ENABLED)
            isScanQrCodeButtonVisible = savedInstanceState.getBoolean(STATE_SCAN_QR_CODE_BUTTON_VISIBLE)
            isScanQrCodeButtonEnabled = savedInstanceState.getBoolean(STATE_SCAN_QR_CODE_BUTTON_ENABLED)

            isLoadingProgressVisible = savedInstanceState.getBoolean(STATE_LOADING_PROGRESS_VISIBLE)
            isImportProgressVisible = savedInstanceState.getBoolean(STATE_IMPORT_PROGRESS_VISIBLE)
            statusText = savedInstanceState.getEnum(STATE_STATUS_TEXT, StatusText.HIDDEN)

            if (!hasDocumentBeenRead) return@updateUiModel

            val generalSettingsItem = if (savedInstanceState.getBoolean(STATE_CONTAINS_GENERAL_SETTINGS)) {
                val includeGeneralSettings = savedInstanceState.getBoolean(STATE_INCLUDE_GENERAL_SETTINGS)
                val generalSettingsImportState = savedInstanceState.getEnum(
                    STATE_GENERAL_SETTINGS_IMPORT_STATUS,
                    ImportStatus.NOT_AVAILABLE,
                )

                SettingsListItem.GeneralSettings().apply {
                    selected = includeGeneralSettings
                    importStatus = generalSettingsImportState
                    enabled = !hasImportStarted
                }
            } else {
                null
            }

            val savedAccountList = BundleCompat.getParcelableArrayList(
                savedInstanceState,
                STATE_ACCOUNT_LIST,
                SavedAccountState::class.java,
            ) ?: error("Saved account list is missing")

            savedAccountList.forEach { saved ->
                accountsMap[saved.accountIndex] = saved.accountUuid
                accountStateMap[saved.accountIndex] = AccountState(
                    saved.incomingServerName,
                    saved.outgoingServerName,
                    saved.incomingServerPasswordNeeded,
                    saved.outgoingServerPasswordNeeded,
                )
            }

            val accountSettingsItems = savedAccountList.map { saved ->
                SettingsListItem.Account(saved.accountIndex, saved.displayName).apply {
                    selected = saved.selected
                    importStatus = saved.importStatus
                    enabled = if (hasImportStarted) {
                        saved.importStatus.isActionRequired
                    } else {
                        true
                    }
                }
            }

            settingsList = if (generalSettingsItem != null) {
                listOf(generalSettingsItem) + accountSettingsItems
            } else {
                accountSettingsItems
            }
        }
    }

    fun saveInstanceState(outState: Bundle) {
        with(uiModel) {
            outState.putBoolean(STATE_SETTINGS_LIST_VISIBLE, isSettingsListVisible)
            outState.putBoolean(STATE_SETTINGS_LIST_ENABLED, isSettingsListEnabled)
            outState.putEnum(STATE_IMPORT_BUTTON, importButton)
            outState.putEnum(STATE_CLOSE_BUTTON, closeButton)
            outState.putEnum(STATE_CLOSE_BUTTON_LABEL, closeButtonLabel)
            outState.putBoolean(STATE_PICK_DOCUMENT_BUTTON_VISIBLE, isPickDocumentButtonVisible)
            outState.putBoolean(STATE_PICK_DOCUMENT_BUTTON_ENABLED, isPickDocumentButtonEnabled)
            outState.putBoolean(STATE_SCAN_QR_CODE_BUTTON_VISIBLE, isScanQrCodeButtonVisible)
            outState.putBoolean(STATE_SCAN_QR_CODE_BUTTON_ENABLED, isScanQrCodeButtonEnabled)
            outState.putBoolean(STATE_LOADING_PROGRESS_VISIBLE, isLoadingProgressVisible)
            outState.putBoolean(STATE_IMPORT_PROGRESS_VISIBLE, isImportProgressVisible)
            outState.putEnum(STATE_STATUS_TEXT, statusText)
            outState.putString(STATE_CURRENTLY_AUTHORIZING_ACCOUNT_UUID, currentlyAuthorizingAccountUuid)

            if (hasDocumentBeenRead) {
                val containsGeneralSettings = this@SettingsImportViewModel.containsGeneralSettings
                outState.putBoolean(STATE_CONTAINS_GENERAL_SETTINGS, containsGeneralSettings)
                if (containsGeneralSettings) {
                    outState.putBoolean(STATE_INCLUDE_GENERAL_SETTINGS, includeGeneralSettings)
                    outState.putEnum(STATE_GENERAL_SETTINGS_IMPORT_STATUS, generalSettingsImportStatus)
                }
                outState.putParcelableArrayList(STATE_ACCOUNT_LIST, createSavedAccountList())
            }
        }

        outState.putParcelable(STATE_CONTENT_URI, contentUri)
    }

    fun setAction(action: SettingsImportAction) {
        this.action = action

        if (!wasActionHandled) {
            wasActionHandled = true

            when (action) {
                SettingsImportAction.Overview -> Unit
                SettingsImportAction.ScanQrCode -> onScanQrCodeButtonClicked()
            }
        }
    }

    fun onPickDocumentButtonClicked() {
        updateUiModel {
            disablePickButtons()
        }

        sendActionEvent(Action.PickDocument)
    }

    fun onScanQrCodeButtonClicked() {
        updateUiModel {
            disablePickButtons()
        }

        sendActionEvent(Action.ScanQrCode)
    }

    fun onDocumentPickCanceled() {
        if (action == SettingsImportAction.ScanQrCode) {
            abandonSource()
            sendActionEvent(Action.Close(importSuccess = false))
        } else {
            updateUiModel {
                enablePickButtons()
            }
        }
    }

    fun onDocumentPicked(contentUri: Uri) {
        if (uiModel.isLoadingProgressVisible || uiModel.isImportProgressVisible) {
            // A duplicate result must not replace the source of a read or committing import.
            if (this.contentUri?.isSameSource(contentUri) != true) {
                retireQrCodeHandoff(contentUri, sourceOperation)
            }
            return
        }
        val previousSource = this.contentUri
        if (previousSource != null && !previousSource.isSameSource(contentUri)) {
            retireQrCodeHandoff(previousSource, sourceOperation)
        }
        updateUiModel {
            showLoadingProgress()
        }

        startReadSettingsFile(contentUri)
    }

    fun onImportButtonClicked() {
        val source = contentUri ?: return
        if (uiModel.isLoadingProgressVisible || uiModel.isImportProgressVisible) return
        updateUiModel {
            showImportingProgress()
        }

        startImportSettings(source)
    }

    fun onCloseButtonClicked() {
        abandonSource()
        sendActionEvent(Action.Close(importSuccess = uiModel.wasAccountImportSuccessful))
    }

    fun abandonSource() {
        val source = contentUri ?: return
        contentUri = null
        retireQrCodeHandoff(source, sourceOperation)
    }

    private fun retireQrCodeHandoff(source: Uri, operation: Job? = null) {
        if (qrCodeSettingsReleaser == null) return
        qrHandoffCleanupScope.launch(backgroundDispatcher) {
            operation?.join()
            releaseQrCodeHandoff(source)
        }
    }

    fun onSettingsListItemClicked(position: Int) {
        val settingsListItem = uiModel.settingsList.getOrNull(position) ?: return
        if (!uiModel.isSettingsListEnabled || !settingsListItem.enabled) return
        when (settingsListItem.importStatus) {
            ImportStatus.NOT_AVAILABLE -> updateUiModel {
                toggleSettingsListItemSelection(position)
            }

            ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED -> {
                startAuthorization(settingsListItem as SettingsListItem.Account)
            }

            ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED -> {
                showPasswordPromptDialog(settingsListItem as SettingsListItem.Account)
            }

            else -> Unit
        }
    }

    fun onPasswordPromptResult(result: PasswordPromptResult) {
        val index = getListIndexOfAccount(result.accountUuid)
        val item = uiModel.settingsList.getOrNull(index) ?: return
        if (item.importStatus != ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED || !item.enabled) return

        updateUiModel { item.enabled = false }
        val accountId = AccountIdFactory.of(result.accountUuid)
        viewModelScope.launch {
            val saved = withContext(backgroundDispatcher + NonCancellable) {
                val credentialsCommitted = try {
                    accountActivator.saveAccountPasswords(
                        accountId, result.incomingServerPassword, result.outgoingServerPassword,
                    )
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    logger.error(TAG) { "Could not save imported account passwords" }
                    false
                }
                if (credentialsCommitted) refreshActivatedAccount(accountId)
                credentialsCommitted
            }

            val currentIndex = getListIndexOfAccount(result.accountUuid)
            if (uiModel.settingsList.getOrNull(currentIndex) === item) {
                updateUiModel {
                    if (saved) {
                        setSettingsListState(currentIndex, ImportStatus.IMPORT_SUCCESS)
                        updateCloseButtonAndImportStatusText()
                    } else {
                        item.enabled = true
                        statusText = StatusText.PASSWORD_SAVE_FAILURE
                    }
                }
            }
        }
    }

    fun onReturnAfterAuthorizationCanceled() {
        currentlyAuthorizingAccountUuid = null
    }

    fun onReturnAfterAuthorization() {
        val accountUuid = currentlyAuthorizingAccountUuid ?: return
        currentlyAuthorizingAccountUuid = null
        val index = getListIndexOfAccount(accountUuid)
        val item = uiModel.settingsList.getOrNull(index) ?: return
        if (item.importStatus != ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED) return

        // OAuthFlowActivity returns success only after its authorization state has committed.
        updateUiModel {
            setSettingsListState(index, ImportStatus.IMPORT_SUCCESS)
            updateCloseButtonAndImportStatusText()
        }
        viewModelScope.launch {
            withContext(backgroundDispatcher + NonCancellable) {
                refreshActivatedAccount(AccountIdFactory.of(accountUuid))
            }
        }
    }

    private fun refreshActivatedAccount(accountId: AccountId) {
        try {
            accountActivator.enableAccount(accountId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Credentials already committed. Normal account sync can recover service scheduling.
            logger.error(TAG) { "Could not refresh imported account" }
        }
    }

    private fun getListIndexOfAccount(accountUuid: String): Int {
        return uiModel.settingsList.indexOfFirst {
            it is SettingsListItem.Account && accountsMap[it.accountIndex] == accountUuid
        }
    }

    private fun startReadSettingsFile(contentUri: Uri) {
        this.contentUri = contentUri

        sourceOperation = viewModelScope.launch {
            try {
                val (elapsed, contents) = measureRealtimeMillisWithResult {
                    withContext(backgroundDispatcher) {
                        readSettings(contentUri)
                    }
                }

                if (elapsed < MIN_PROGRESS_DURATION) {
                    delay(MIN_PROGRESS_DURATION - elapsed)
                }

                accountsMap = contents.accounts
                    .asSequence()
                    .mapIndexed { index, account -> index to account.uuid }
                    .toMap(mutableMapOf())

                val items = mutableListOf<SettingsListItem>()
                if (contents.globalSettings) {
                    items.add(SettingsListItem.GeneralSettings())
                }
                contents.accounts.mapIndexedTo(items) { index, accountDescription ->
                    SettingsListItem.Account(index, accountDescription.name)
                }

                updateUiModel {
                    initializeSettingsList(items)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                logger.error(TAG) { "Error reading settings file" }

                updateUiModel {
                    showReadFailureText()
                }
            }
        }
    }

    private fun startImportSettings(contentUri: Uri) {
        sourceOperation = viewModelScope.launch {
            try {
                val containsGeneralSettings = this@SettingsImportViewModel.containsGeneralSettings
                val importGeneralSettings = containsGeneralSettings && includeGeneralSettings
                val importAccounts = selectedAccounts.toList()

                val (elapsed, importResults) = measureRealtimeMillisWithResult {
                    withContext(backgroundDispatcher) {
                        importSettings(contentUri, importGeneralSettings, importAccounts).also { results ->
                            if ((!importGeneralSettings || results.globalSettings) &&
                                results.importedAccounts.size == importAccounts.size &&
                                results.erroneousAccounts.isEmpty()
                            ) {
                                releaseQrCodeHandoff(contentUri)
                            }
                        }
                    }
                }

                if (elapsed < MIN_PROGRESS_DURATION) {
                    delay(MIN_PROGRESS_DURATION - elapsed)
                }

                updateUiModel {
                    if (containsGeneralSettings) {
                        setGeneralSettingsImportStatus(importResults, importGeneralSettings)
                    }
                    setAccountsImportStatus(importResults)

                    updateCloseButtonAndImportStatusText()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                logger.error(TAG) { "Error importing settings" }

                updateUiModel {
                    showImportErrorText()
                }
            }
        }
    }

    private fun releaseQrCodeHandoff(contentUri: Uri) {
        try {
            qrCodeSettingsReleaser?.release(contentUri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            logger.warn(TAG) { "Unable to release QR settings handoff" }
        }
    }

    private fun SettingsImportUiModel.setGeneralSettingsImportStatus(
        importResults: ImportResults,
        importGeneralSettings: Boolean,
    ) {
        val importStatus = when {
            importResults.globalSettings -> ImportStatus.IMPORT_SUCCESS
            importGeneralSettings -> ImportStatus.IMPORT_FAILURE
            else -> ImportStatus.NOT_SELECTED
        }
        setSettingsListState(0, importStatus)
    }

    private fun SettingsImportUiModel.setAccountsImportStatus(importResults: ImportResults) {
        val failedToImport = importResults.erroneousAccounts.map { it.uuid }.toHashSet()
        settingsList.forEachIndexed { index, listItem ->
            if (listItem !is SettingsListItem.Account) return@forEachIndexed

            val accountIndex = listItem.accountIndex
            val accountUuid = accountsMap[accountIndex]

            if (accountUuid in failedToImport) {
                setSettingsListState(index, ImportStatus.IMPORT_FAILURE)
            } else {
                val accountPair = importResults.importedAccounts.firstOrNull { it.original.uuid == accountUuid }
                if (accountPair != null) {
                    accountsMap[accountIndex] = accountPair.imported.uuid
                    listItem.displayName = accountPair.imported.name

                    if (accountPair.authorizationNeeded) {
                        setSettingsListState(index, ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED)
                    } else if (accountPair.incomingPasswordNeeded || accountPair.outgoingPasswordNeeded) {
                        accountStateMap[accountIndex] = AccountState(
                            accountPair.incomingServerName,
                            accountPair.outgoingServerName,
                            accountPair.incomingPasswordNeeded,
                            accountPair.outgoingPasswordNeeded,
                        )

                        setSettingsListState(index, ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED)
                    } else {
                        setSettingsListState(index, ImportStatus.IMPORT_SUCCESS)
                    }
                } else {
                    setSettingsListState(index, ImportStatus.NOT_SELECTED)
                }
            }
        }
    }

    private fun readSettings(contentUri: Uri): ImportContents {
        val inputStream = contentResolver.openInputStream(contentUri)
            ?: error("Failed to open settings file for reading")

        return inputStream.use {
            settingsImporter.getImportStreamContents(inputStream)
        }
    }

    private suspend fun importSettings(
        contentUri: Uri,
        generalSettings: Boolean,
        accounts: List<AccountUuid>,
    ): ImportResults {
        val inputStream = contentResolver.openInputStream(contentUri)
            ?: error("Failed to open settings file for reading")

        return inputStream.use {
            settingsImporter.importSettings(inputStream, generalSettings, accounts)
        }
    }

    private fun startAuthorization(settingsListItem: SettingsListItem.Account) {
        val accountIndex = settingsListItem.accountIndex
        val accountUuid = accountsMap[accountIndex] ?: error("Unknown account index: $accountIndex")
        currentlyAuthorizingAccountUuid = accountUuid

        sendActionEvent(Action.StartAuthorization(accountUuid))
    }

    private fun showPasswordPromptDialog(settingsListItem: SettingsListItem.Account) {
        val accountIndex = settingsListItem.accountIndex

        val accountUuid = accountsMap[accountIndex] ?: error("Unknown account index: $accountIndex")
        val accountState = accountStateMap[accountIndex] ?: error("Missing account state for index: $accountIndex")

        sendActionEvent(
            Action.PasswordPrompt(
                accountUuid,
                settingsListItem.displayName,
                accountState.incomingServerPasswordNeeded,
                accountState.incomingServerName,
                accountState.outgoingServerPasswordNeeded,
                accountState.outgoingServerName,
            ),
        )
    }

    private fun updateUiModel(block: SettingsImportUiModel.() -> Unit) {
        uiModel.block()
        uiModelLiveData.value = uiModel
    }

    private fun sendActionEvent(action: Action) {
        actionLiveData.value = action
    }

    private fun createSavedAccountList(): ArrayList<SavedAccountState> {
        return uiModel.settingsList
            .asSequence()
            .filterIsInstance<SettingsListItem.Account>()
            .map { accountItem ->
                val accountIndex = accountItem.accountIndex
                val accountState = accountStateMap[accountIndex]
                SavedAccountState(
                    accountIndex = accountIndex,
                    displayName = accountItem.displayName,
                    accountUuid = accountsMap[accountIndex] ?: error("Unknown account index: $accountIndex"),
                    selected = accountItem.selected,
                    importStatus = accountItem.importStatus,
                    incomingServerName = accountState?.incomingServerName,
                    outgoingServerName = accountState?.outgoingServerName,
                    incomingServerPasswordNeeded = accountState?.incomingServerPasswordNeeded ?: false,
                    outgoingServerPasswordNeeded = accountState?.outgoingServerPasswordNeeded ?: false,
                )
            }
            .toCollection(ArrayList(uiModel.settingsList.size - 1))
    }

    companion object {
        private const val MIN_PROGRESS_DURATION = 500L

        private const val STATE_SETTINGS_LIST_VISIBLE = "settingsListVisible"
        private const val STATE_SETTINGS_LIST_ENABLED = "settingsListEnabled"
        private const val STATE_IMPORT_BUTTON = "importButton"
        private const val STATE_CLOSE_BUTTON = "closeButton"
        private const val STATE_CLOSE_BUTTON_LABEL = "closeButtonLabel"
        private const val STATE_PICK_DOCUMENT_BUTTON_VISIBLE = "pickDocumentButtonVisible"
        private const val STATE_PICK_DOCUMENT_BUTTON_ENABLED = "pickDocumentButtonEnabled"
        private const val STATE_SCAN_QR_CODE_BUTTON_VISIBLE = "scanQrCodeButtonVisible"
        private const val STATE_SCAN_QR_CODE_BUTTON_ENABLED = "scanQrCodeButtonEnabled"
        private const val STATE_LOADING_PROGRESS_VISIBLE = "loadingProgressVisible"
        private const val STATE_IMPORT_PROGRESS_VISIBLE = "importProgressVisible"
        private const val STATE_STATUS_TEXT = "statusText"
        private const val STATE_CONTAINS_GENERAL_SETTINGS = "containsGeneralSettings"
        private const val STATE_INCLUDE_GENERAL_SETTINGS = "includeGeneralSettings"
        private const val STATE_CONTENT_URI = "contentUri"
        private const val STATE_GENERAL_SETTINGS_IMPORT_STATUS = "generalSettingsImportStatus"
        private const val STATE_ACCOUNT_LIST = "accountList"
        private const val STATE_CURRENTLY_AUTHORIZING_ACCOUNT_UUID = "currentlyAuthorizingAccountUuid"
    }
}

sealed class Action {
    class Close(val importSuccess: Boolean) : Action()
    object PickDocument : Action()
    object ScanQrCode : Action()
    class StartAuthorization(val accountUuid: String) : Action()
    class PasswordPrompt(
        val accountUuid: String,
        val accountName: String,
        val inputIncomingServerPassword: Boolean,
        val incomingServerName: String?,
        val inputOutgoingServerPassword: Boolean,
        val outgoingServerName: String?,
    ) : Action()
}

private class AccountState(
    val incomingServerName: String?,
    val outgoingServerName: String?,
    val incomingServerPasswordNeeded: Boolean,
    val outgoingServerPasswordNeeded: Boolean,
)

@Suppress("LongParameterList")
@Parcelize
private class SavedAccountState(
    val accountIndex: Int,
    val displayName: String,
    val accountUuid: String,
    val selected: Boolean,
    val importStatus: ImportStatus,
    val incomingServerName: String?,
    val outgoingServerName: String?,
    val incomingServerPasswordNeeded: Boolean,
    val outgoingServerPasswordNeeded: Boolean,
) : Parcelable

// FileProvider aliases have the same underlying file despite a different display query or fragment.
private fun Uri.isSameSource(other: Uri): Boolean =
    this == other || (scheme == "content" && other.scheme == scheme && authority == other.authority && path == other.path)
