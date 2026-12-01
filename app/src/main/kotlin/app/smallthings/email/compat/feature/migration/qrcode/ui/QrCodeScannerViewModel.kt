package app.smallthings.email.compat.feature.migration.qrcode.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.domain.entity.AccountData
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodeImageAnalysisProvider
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.DisplayText
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Effect
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Event
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.State
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.UiPermissionState
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8

private typealias PayloadCallback = (String, () -> Boolean) -> Unit
private typealias CameraUseCaseProviderFactory = (PayloadCallback) -> UseCase.CameraUseCasesProvider

@Suppress("TooManyFunctions")
internal class QrCodeScannerViewModel(
    private val qrCodePayloadReader: UseCase.QrCodePayloadReader,
    private val qrCodeSettingsWriter: UseCase.QrCodeSettingsWriter,
    createCameraUseCaseProvider: CameraUseCaseProviderFactory = { callback -> QrCodeImageAnalysisProvider(callback) },
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), QrCodeScannerContract.ViewModel {
    private val supportedPayloadHashes = mutableSetOf<ByteString>()
    private val unsupportedPayloadHashes = ArrayDeque<ByteString>()
    private val accountDataBySequence = mutableMapOf<Int, AccountData>()
    private val scanInProgress = AtomicBoolean()

    private var totalCount = 0
    private var importStarted = false

    override val cameraUseCasesProvider: UseCase.CameraUseCasesProvider =
        createCameraUseCaseProvider(::handleQrCodeScanned)

    override fun event(event: Event) {
        when (event) {
            Event.StartScreen -> handleOneTimeEvent(event, ::handleStartScreen)
            is Event.CameraPermissionResult -> handleCameraPermissionResult(event.success)
            Event.GoToSettingsClicked -> handleGoToSettingsClicked()
            Event.ReturnedFromAppInfoScreen -> handleReturnedFromAndroidSettings()
            Event.DoneClicked -> handleDoneClicked()
        }
    }

    private fun handleStartScreen() {
        requestCameraPermission()
    }

    private fun handleCameraPermissionResult(success: Boolean) {
        updateState {
            it.copy(cameraPermissionState = if (success) UiPermissionState.Granted else UiPermissionState.Denied)
        }
    }

    private fun handleGoToSettingsClicked() {
        emitEffect(Effect.GoToAppInfoScreen)

        viewModelScope.launch {
            // Delay updating the UI to make sure Android's app settings screen is active and our activity is paused.
            // We want to prevent QrCodeScannerContent triggering the permission dialog again before the user had a
            // chance to enter Android's app settings screen.
            delay(APP_SETTINGS_DELAY)

            updateState {
                it.copy(cameraPermissionState = UiPermissionState.Waiting)
            }
        }
    }

    private fun handleReturnedFromAndroidSettings() {
        updateState {
            it.copy(cameraPermissionState = UiPermissionState.Unknown)
        }

        requestCameraPermission()
    }

    private fun requestCameraPermission() {
        emitEffect(Effect.RequestCameraPermission)
    }

    private fun acceptsScan(isBound: () -> Boolean): Boolean =
        isBound() && state.value.cameraPermissionState == UiPermissionState.Granted &&
            !importStarted && state.value.displayText != DisplayText.SettingsWriteFailed

    private fun handleQrCodeScanned(payload: String, isBound: () -> Boolean) {
        if (!scanInProgress.compareAndSet(false, true)) return
        viewModelScope.launch {
            if (!acceptsScan(isBound)) return@launch

            val payloadHash = withContext(backgroundDispatcher) { payload.sha1 }
            if (payloadHash in supportedPayloadHashes || payloadHash in unsupportedPayloadHashes) return@launch

            val accountData = withContext(backgroundDispatcher) { qrCodePayloadReader.read(payload) }
            // Done can submit the current selection while the parser is off Main.
            if (!acceptsScan(isBound)) return@launch

            if (accountData != null && accountData.sequenceNumber in 1..accountData.sequenceEnd) {
                handleSupportedPayload(accountData, payloadHash)
            } else {
                if (unsupportedPayloadHashes.size >= MAX_NUMBER_OF_UNSUPPORTED_PAYLOADS) {
                    unsupportedPayloadHashes.removeFirst()
                }
                unsupportedPayloadHashes.add(payloadHash)
                updateState { it.copy(displayText = DisplayText.UnsupportedQrCode) }
            }
        }.invokeOnCompletion { scanInProgress.set(false) }
    }

    private fun handleSupportedPayload(accountData: AccountData, payloadHash: ByteString) {
        if (accountData.sequenceEnd != totalCount) {
            supportedPayloadHashes.clear()
            accountDataBySequence.clear()
            totalCount = accountData.sequenceEnd
        }
        // Different bytes at an already-scanned index are not another part of this sequence.
        if (accountData.sequenceNumber in accountDataBySequence) return

        supportedPayloadHashes.add(payloadHash)
        accountDataBySequence[accountData.sequenceNumber] = accountData
        val count = accountDataBySequence.size
        updateState { it.copy(displayText = DisplayText.ProgressText(count, totalCount)) }
        if (count == totalCount) startAccountImport()
    }

    private fun handleDoneClicked() {
        startAccountImport()
    }

    private fun startAccountImport() {
        if (importStarted) return
        importStarted = true
        val accounts = accountDataBySequence.values.sortedBy { it.sequenceNumber }.flatMap { it.accounts }
        if (accounts.isEmpty()) {
            emitEffect(Effect.Cancel)
            return
        }

        viewModelScope.launch {
            val contentUri = try {
                withContext(backgroundDispatcher) { qrCodeSettingsWriter.write(accounts) }
            } catch (_: IOException) {
                showSettingsWriteFailure()
                return@launch
            } catch (_: SecurityException) {
                showSettingsWriteFailure()
                return@launch
            } catch (_: IllegalArgumentException) {
                // FileProvider reports a missing or invalid configured provider path this way.
                showSettingsWriteFailure()
                return@launch
            }
            emitEffect(Effect.ReturnResult(contentUri))
        }
    }

    private fun showSettingsWriteFailure() {
        importStarted = false
        updateState { it.copy(displayText = DisplayText.SettingsWriteFailed) }
    }

    private val String.sha1: ByteString
        get() = encodeUtf8().sha1()
}

private const val APP_SETTINGS_DELAY = 100L
private const val MAX_NUMBER_OF_UNSUPPORTED_PAYLOADS = 5
