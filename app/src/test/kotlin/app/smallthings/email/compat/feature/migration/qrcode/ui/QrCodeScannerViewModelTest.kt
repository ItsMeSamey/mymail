package app.smallthings.email.compat.feature.migration.qrcode.ui

import android.app.Application
import app.smallthings.email.core.android.testing.mvi.MviContext
import app.smallthings.email.core.android.testing.mvi.MviTurbines
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.QrCodePayloadReader
import app.smallthings.email.compat.feature.migration.qrcode.payload.FakeDeletePolicyProvider
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadAdapter
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadMapper
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadParser
import app.smallthings.email.compat.feature.migration.qrcode.payload.QrCodePayloadValidator
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.DisplayText
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Effect
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Event
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.State
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.UiPermissionState
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.legacy.logging.Log
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class QrCodeScannerViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        Log.logger = TestLogger()
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `user grants camera permission`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            userGrantsCameraPermission()

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user denies camera permission`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            userDeniesCameraPermission()

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user grants camera permission via android app settings`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemDeniesCameraPermission()

            userClicksGoToSettings()
            userReturnsFromAppInfoScreen()
            systemGrantsCameraPermission()

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `released camera or denied permission cannot import a late QR result`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()
            systemDeniesCameraPermission()

            userScansQrCode(1, 1)
            ensureThatAllEventsAreConsumed()
            systemGrantsCameraPermission()

            var bound = true
            afterReadingPayload = { bound = false }
            userScansQrCode(1, 1, isBound = { bound })
            ensureThatAllEventsAreConsumed()
            afterReadingPayload = {}
            userScansQrCode(1, 1, isBound = { false })
            ensureThatAllEventsAreConsumed()
            userScansQrCode(1, 1)
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 1)
            assertScanResult(expectedNumberOfAccounts = 1)
            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user successfully scans one QR code`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 1)
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 1)

            assertScanResult(expectedNumberOfAccounts = 1)

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user successfully scans two QR codes`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 2)
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 2)

            userScansQrCode(sequenceNumber = 2, sequenceEnd = 2)
            assertScannedStatus(expectedScannedCount = 2, expectedScannedTotal = 2)

            assertScanResult(expectedNumberOfAccounts = 2)

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `duplicate sequence positions do not finish import and Done cannot write twice`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansQrCode(sequenceNumber = 2, sequenceEnd = 2, accountName = "Second")
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 2)
            userScansQrCode(sequenceNumber = 2, sequenceEnd = 2, accountName = "Conflicting second")
            assertNoScanResult()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 2, accountName = "First")
            assertScannedStatus(expectedScannedCount = 2, expectedScannedTotal = 2)
            userClicksDoneButton()

            assertScanResult(expectedNumberOfAccounts = 2)
            assertImportedAccountNames(listOf("First", "Second"))
            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `failed settings write can be retried with the same scanned accounts`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()
            failNextSettingsWrite()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 1, accountName = "Saved scan")
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 1)
            assertSettingsWriteFailed()
            assertNoScanResult()

            userClicksDoneButton()
            assertScanResult(expectedNumberOfAccounts = 1)
            assertImportedAccountNames(listOf("Saved scan"))
            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user clicks Done button after one of two QR codes was scanned`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 2)
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 2)

            userClicksDoneButton()
            assertScanResult(expectedNumberOfAccounts = 1)

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user clicks Done button without any QR codes having been successfully scanned`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userClicksDoneButton()
            assertScanCancel()

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user scans unsupported QR code`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansUnsupportedQrCode()
            assertUnsupportedQrCodeStatus()

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user scans supported QR code after unsupported QR code`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansUnsupportedQrCode()
            assertUnsupportedQrCodeStatus()

            userScansQrCode(sequenceNumber = 1, sequenceEnd = 2)
            assertScannedStatus(expectedScannedCount = 1, expectedScannedTotal = 2)

            ensureThatAllEventsAreConsumed()
        }
    }

    @Test
    fun `user scans same unsupported QR code more than once`() = runMviTest {
        with(QrCodeScannerScreenRobot(mviContext = this)) {
            startScreen()
            systemGrantsCameraPermission()

            userScansUnsupportedQrCode()
            assertUnsupportedQrCodeStatus()

            userScansUnsupportedQrCode()
            assertCurrentState(
                State(
                    cameraPermissionState = UiPermissionState.Granted,
                    displayText = DisplayText.UnsupportedQrCode,
                ),
            )

            ensureThatAllEventsAreConsumed()
        }
    }
}

private class QrCodeScannerScreenRobot(
    private val mviContext: MviContext,
) {
    private val qrCodeSettingsWriter = FakeQrCodeSettingsWriter()
    var afterReadingPayload: () -> Unit = {}
    private val payloadReader = QrCodePayloadReader(
        parser = QrCodePayloadParser(QrCodePayloadAdapter()),
        mapper = QrCodePayloadMapper(
            qrCodePayloadValidator = QrCodePayloadValidator(),
            deletePolicyProvider = FakeDeletePolicyProvider(),
        ),
    )
    private val viewModel = QrCodeScannerViewModel(
        qrCodePayloadReader = UseCase.QrCodePayloadReader { payload ->
            payloadReader.read(payload).also { afterReadingPayload() }
        },
        qrCodeSettingsWriter = qrCodeSettingsWriter,
        createCameraUseCaseProvider = { listener ->
            qrCodeListener = listener
            UseCase.CameraUseCasesProvider { emptyList() }
        },
        backgroundDispatcher = Dispatchers.Unconfined,
    )
    private lateinit var qrCodeListener: (String, () -> Boolean) -> Unit
    private lateinit var turbines: MviTurbines<State, Effect>

    private val initialState = State()

    suspend fun startScreen() {
        turbines = mviContext.turbinesWithInitialStateCheck(viewModel, initialState)

        viewModel.event(Event.StartScreen)

        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.RequestCameraPermission)
    }

    suspend fun userGrantsCameraPermission() {
        grantCameraPermission()
    }

    suspend fun systemGrantsCameraPermission() {
        grantCameraPermission()
    }

    private suspend fun grantCameraPermission() {
        viewModel.event(Event.CameraPermissionResult(success = true))

        assertThat(turbines.awaitStateItem()).isEqualTo(State(cameraPermissionState = UiPermissionState.Granted))
    }

    suspend fun userDeniesCameraPermission() {
        denyCameraPermission()
    }

    suspend fun systemDeniesCameraPermission() {
        denyCameraPermission()
    }

    private suspend fun denyCameraPermission() {
        viewModel.event(Event.CameraPermissionResult(success = false))

        assertThat(turbines.awaitStateItem()).isEqualTo(State(cameraPermissionState = UiPermissionState.Denied))
    }

    suspend fun userClicksGoToSettings() {
        viewModel.event(Event.GoToSettingsClicked)

        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.GoToAppInfoScreen)
        assertThat(turbines.awaitStateItem()).isEqualTo(State(cameraPermissionState = UiPermissionState.Waiting))
    }

    suspend fun userReturnsFromAppInfoScreen() {
        viewModel.event(Event.ReturnedFromAppInfoScreen)

        assertThat(turbines.awaitStateItem()).isEqualTo(State(cameraPermissionState = UiPermissionState.Unknown))
        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.RequestCameraPermission)
    }

    fun userScansQrCode(
        sequenceNumber: Int,
        sequenceEnd: Int,
        accountName: String = "My Account",
        isBound: () -> Boolean = { true },
    ) {
        val payload = """[1,[$sequenceNumber,$sequenceEnd],""" +
            """[0,"imap.domain.example",993,3,2,"username","$accountName"],""" +
            """[[[0,"smtp.domain.example",587,2,1,"username"],""" +
            """["user@domain.example","Firstname Lastname"]]]]"""

        qrCodeListener(payload, isBound)
    }

    fun userScansUnsupportedQrCode() {
        qrCodeListener("Unsupported QR code payload") { true }
    }

    fun userClicksDoneButton() {
        viewModel.event(Event.DoneClicked)
    }

    fun failNextSettingsWrite() {
        qrCodeSettingsWriter.failNextWrite = true
    }

    suspend fun assertSettingsWriteFailed() {
        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(cameraPermissionState = UiPermissionState.Granted, displayText = DisplayText.SettingsWriteFailed),
        )
    }

    suspend fun assertScannedStatus(expectedScannedCount: Int, expectedScannedTotal: Int) {
        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                cameraPermissionState = UiPermissionState.Granted,
                displayText = DisplayText.ProgressText(
                    scannedCount = expectedScannedCount,
                    totalCount = expectedScannedTotal,
                ),
            ),
        )
    }

    suspend fun assertUnsupportedQrCodeStatus() {
        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                cameraPermissionState = UiPermissionState.Granted,
                displayText = DisplayText.UnsupportedQrCode,
            ),
        )
    }

    fun assertCurrentState(expectedState: State) {
        assertThat(viewModel.state.value).isEqualTo(expectedState)
    }

    suspend fun assertScanResult(expectedNumberOfAccounts: Int) {
        assertThat(turbines.awaitEffectItem()).isInstanceOf<Effect.ReturnResult>()
        assertThat(qrCodeSettingsWriter.arguments).isNotNull().hasSize(expectedNumberOfAccounts)
    }

    fun assertNoScanResult() {
        turbines.effectTurbine.expectNoEvents()
        assertThat(qrCodeSettingsWriter.arguments).isNull()
    }

    fun assertImportedAccountNames(names: List<String>) {
        assertThat(qrCodeSettingsWriter.arguments?.map { it.accountName }).isEqualTo(names)
    }

    suspend fun assertScanCancel() {
        assertThat(turbines.awaitEffectItem()).isInstanceOf<Effect.Cancel>()
        assertThat(qrCodeSettingsWriter.arguments).isNull()
    }

    fun ensureThatAllEventsAreConsumed() {
        turbines.effectTurbine.ensureAllEventsConsumed()
        turbines.stateTurbine.ensureAllEventsConsumed()
    }
}
