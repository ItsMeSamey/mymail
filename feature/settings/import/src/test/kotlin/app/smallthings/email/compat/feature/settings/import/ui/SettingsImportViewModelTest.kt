package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.lifecycle.Observer
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract.AccountActivator
import assertk.all
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import app.smallthings.email.legacy.preferences.AccountDescription
import app.smallthings.email.legacy.preferences.AccountDescriptionPair
import app.smallthings.email.legacy.preferences.ImportContents
import app.smallthings.email.legacy.preferences.ImportResults
import app.smallthings.email.legacy.preferences.SettingsImportExportException
import app.smallthings.email.legacy.preferences.SettingsImporter
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import org.mockito.Mockito.mockingDetails
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doReturnConsecutively
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SettingsImportViewModelTest {
    private val testScope = TestScope()
    private val contentResolver = mock<ContentResolver>()
    private val settingsImporter = mock<SettingsImporter>()
    private val accountActivator = mock<AccountActivator>()
    private val releasedHandoffs = mutableListOf<Uri>()
    private val viewModel = SettingsImportViewModel(
        contentResolver = contentResolver,
        settingsImporter = settingsImporter,
        accountActivator = accountActivator,
        backgroundDispatcher = Dispatchers.Unconfined,
        viewModelScope = testScope,
        logger = TestLogger(),
        qrCodeSettingsReleaser = { uri -> releasedHandoffs.add(uri) },
    )

    @Test
    fun `scanQrCodeButton should be available for settings import`() {
        viewModel.initialize()

        val uiModel = viewModel.getUiModel().value!!
        assertThat(uiModel.isScanQrCodeButtonVisible).isTrue()
    }

    @Test
    fun `canceling picking a settings file should enable buttons`() {
        viewModel.initialize()
        val uiModelLiveData = viewModel.getUiModel()

        viewModel.onPickDocumentButtonClicked()
        viewModel.onDocumentPickCanceled()

        assertThat(uiModelLiveData.value!!.isPickDocumentButtonEnabled).isTrue()
        assertThat(uiModelLiveData.value!!.isScanQrCodeButtonEnabled).isTrue()
    }

    @Test
    fun `picking a settings file should show loading progress, then settings list`() {
        viewModel.initialize()
        val uiModelLiveData = viewModel.getUiModel()

        viewModel.onPickDocumentButtonClicked()
        viewModel.onDocumentPicked("content://settings/export".toUri())

        assertThat(uiModelLiveData.value!!.isLoadingProgressVisible).isTrue()
        assertThat(uiModelLiveData.value!!.isPickDocumentButtonVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isScanQrCodeButtonVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isSettingsListVisible).isFalse()

        val inputStream = "".byteInputStream()
        contentResolver.stub {
            on { openInputStream("content://settings/export".toUri()) } doReturn inputStream
        }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(
                globalSettings = false,
                accounts = listOf(
                    AccountDescription(name = "Account 1", uuid = "uuid-1"),
                    AccountDescription(name = "Account 2", uuid = "uuid-2"),
                ),
            )
        }

        // Read the selected settings file
        testScope.testScheduler.advanceUntilIdle()

        assertThat(uiModelLiveData.value!!.isLoadingProgressVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isPickDocumentButtonVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isScanQrCodeButtonVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isSettingsListVisible).isTrue()
        assertThat(uiModelLiveData.value!!.settingsList).all {
            hasSize(2)
            index(0).isInstanceOf<SettingsListItem.Account>()
                .prop(SettingsListItem.Account::displayName).isEqualTo("Account 1")
            index(1).isInstanceOf<SettingsListItem.Account>()
                .prop(SettingsListItem.Account::displayName).isEqualTo("Account 2")
        }
    }

    @Test
    fun `failure to import settings from a settings file should show error message`() {
        viewModel.initialize()
        val uiModelLiveData = viewModel.getUiModel()

        viewModel.onPickDocumentButtonClicked()
        viewModel.onDocumentPicked("content://settings/export".toUri())

        val inputStream = "".byteInputStream()
        contentResolver.stub {
            on { openInputStream("content://settings/export".toUri()) } doReturn inputStream
        }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doThrow SettingsImportExportException()
        }

        // Read the selected settings file
        testScope.testScheduler.advanceUntilIdle()

        assertThat(uiModelLiveData.value!!.isLoadingProgressVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isPickDocumentButtonVisible).isTrue()
        assertThat(uiModelLiveData.value!!.isScanQrCodeButtonVisible).isTrue()
        assertThat(uiModelLiveData.value!!.isSettingsListVisible).isFalse()
        assertThat(uiModelLiveData.value!!.statusText).isEqualTo(StatusText.IMPORT_READ_FAILURE)
    }

    @Test
    fun `document provider failure reports a private diagnostic`() {
        val logger = mock<Logger>()
        val model = SettingsImportViewModel(
            contentResolver = contentResolver,
            settingsImporter = settingsImporter,
            accountActivator = accountActivator,
            backgroundDispatcher = Dispatchers.Unconfined,
            viewModelScope = testScope,
            logger = logger,
        )
        val uri = "content://fixture/synthetic-private-name".toUri()
        contentResolver.stub {
            on { openInputStream(uri) } doThrow SecurityException("synthetic-provider-detail")
        }

        model.initialize()
        model.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()

        assertThat(model.getUiModel().value!!.statusText).isEqualTo(StatusText.IMPORT_READ_FAILURE)
        val logged = mockingDetails(logger).invocations.flatMap { invocation ->
            invocation.arguments.filterIsInstance<Function0<*>>().map { it.invoke().toString() }
        }
        assertThat(logged).isEqualTo(listOf("Error reading settings file"))
        assertThat(mockingDetails(logger).invocations.any { invocation ->
            invocation.arguments.any { it is Throwable }
        }).isFalse()
    }

    @Test
    fun `successfully importing settings from a settings file should show success message`() {
        viewModel.initialize()
        val uiModelLiveData = viewModel.getUiModel()

        viewModel.onPickDocumentButtonClicked()
        viewModel.onDocumentPicked("content://settings/export".toUri())

        val inputStream = "".byteInputStream()
        contentResolver.stub {
            on { openInputStream("content://settings/export".toUri()) } doReturn inputStream
        }
        val accountOne = AccountDescription(name = "Account 1", uuid = "uuid-1")
        val accountTwo = AccountDescription(name = "Account 2", uuid = "uuid-2")
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(
                globalSettings = false,
                accounts = listOf(
                    accountOne,
                    accountTwo,
                ),
            )
        }

        // Read the selected settings file
        testScope.testScheduler.advanceUntilIdle()

        // Deselect second account
        viewModel.onSettingsListItemClicked(1)

        viewModel.onImportButtonClicked()

        assertThat(uiModelLiveData.value!!.isImportProgressVisible).isTrue()
        assertThat(uiModelLiveData.value!!.isSettingsListEnabled).isFalse()
        assertThat(uiModelLiveData.value!!.importButton).isEqualTo(ButtonState.INVISIBLE)
        assertThat(uiModelLiveData.value!!.statusText).isEqualTo(StatusText.IMPORTING_PROGRESS)

        settingsImporter.stub {
            on { importSettings(inputStream, false, listOf("uuid-1")) } doReturn ImportResults(
                globalSettings = false,
                importedAccounts = listOf(
                    AccountDescriptionPair(
                        original = accountOne,
                        imported = accountOne,
                        authorizationNeeded = false,
                        incomingPasswordNeeded = false,
                        outgoingPasswordNeeded = false,
                        incomingServerName = "irrelevant",
                        outgoingServerName = "irrelevant",
                    ),
                ),
                erroneousAccounts = emptyList(),
            )
        }

        // Import settings
        testScope.testScheduler.advanceUntilIdle()

        assertThat(uiModelLiveData.value!!.isImportProgressVisible).isFalse()
        assertThat(uiModelLiveData.value!!.isSettingsListEnabled).isTrue()
        assertThat(uiModelLiveData.value!!.importButton).isEqualTo(ButtonState.GONE)
        assertThat(uiModelLiveData.value!!.closeButton).isEqualTo(ButtonState.ENABLED)
        assertThat(uiModelLiveData.value!!.closeButtonLabel).isEqualTo(CloseButtonLabel.OK)
        assertThat(uiModelLiveData.value!!.statusText).isEqualTo(StatusText.IMPORT_SUCCESS)
    }

    @Test
    fun `QR source remains during selection and is released after committed import`() = testScope.runTest {
        val uri = "content://fixture/scanner".toUri()
        val inputStream = "".byteInputStream()
        contentResolver.stub { on { openInputStream(uri) } doReturn inputStream }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(true, emptyList())
            on { importSettings(inputStream, true, emptyList()) } doAnswer {
                assertThat(releasedHandoffs).isEqualTo(emptyList())
                ImportResults(true, emptyList(), emptyList())
            }
        }

        viewModel.initialize()
        viewModel.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()
        assertThat(releasedHandoffs).isEqualTo(emptyList())

        viewModel.onImportButtonClicked()
        testScope.testScheduler.advanceUntilIdle()
        assertThat(releasedHandoffs).isEqualTo(listOf(uri))
    }

    @Test
    fun `failed read and canceled replacement retain source until another document is selected`() = testScope.runTest {
        val first = "content://fixture/failed-qr".toUri()
        val second = "content://fixture/replacement-qr".toUri()
        val stream = "".byteInputStream()
        contentResolver.stub {
            on { openInputStream(first) } doThrow IllegalStateException("Synthetic read error")
            on { openInputStream(second) } doReturn stream
        }
        settingsImporter.stub { on { getImportStreamContents(stream) } doReturn ImportContents(true, emptyList()) }

        viewModel.initialize()
        viewModel.onDocumentPicked(first)
        testScope.testScheduler.advanceUntilIdle()
        assertThat(viewModel.getUiModel().value!!.statusText).isEqualTo(StatusText.IMPORT_READ_FAILURE)
        viewModel.onPickDocumentButtonClicked()
        viewModel.onDocumentPickCanceled()
        assertThat(releasedHandoffs).isEqualTo(emptyList())

        viewModel.onDocumentPicked(second)
        testScope.testScheduler.advanceUntilIdle()
        assertThat(releasedHandoffs).isEqualTo(listOf(first))
        assertThat(viewModel.getUiModel().value!!.importButton).isEqualTo(ButtonState.ENABLED)

        viewModel.onCloseButtonClicked()
        viewModel.abandonSource()
        testScope.testScheduler.advanceUntilIdle()
        assertThat(releasedHandoffs).isEqualTo(listOf(first, second))
    }

    @Test
    fun `abandon and late duplicate picker result both wait for the import second read`() = testScope.runTest {
        val uri = "content://fixture/retained-qr".toUri()
        val firstRead = "".byteInputStream()
        val secondRead = "".byteInputStream()
        contentResolver.stub { on { openInputStream(uri) } doReturnConsecutively listOf(firstRead, secondRead) }
        settingsImporter.stub {
            on { getImportStreamContents(firstRead) } doReturn ImportContents(true, emptyList())
            on { importSettings(secondRead, true, emptyList()) } doAnswer {
                assertThat(releasedHandoffs).isEqualTo(emptyList())
                ImportResults(false, emptyList(), emptyList())
            }
        }

        viewModel.initialize()
        viewModel.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()
        viewModel.onImportButtonClicked()
        viewModel.abandonSource()
        viewModel.onDocumentPicked(uri)
        assertThat(releasedHandoffs).isEqualTo(emptyList())
        testScope.testScheduler.advanceUntilIdle()

        verify(settingsImporter).importSettings(secondRead, true, emptyList())
        assertThat(releasedHandoffs).isEqualTo(listOf(uri, uri))
    }

    @Test
    fun `password save failure stays retryable and postcommit refresh failure does not undo success`() {
        val uri = "content://fixture/import".toUri()
        val uuid = "12345678-1234-1234-1234-123456789abc"
        val accountId = AccountIdFactory.of(uuid)
        val account = AccountDescription(name = "Synthetic account", uuid = uuid)
        val inputStream = "".byteInputStream()
        contentResolver.stub { on { openInputStream(uri) } doReturn inputStream }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(false, listOf(account))
            on { importSettings(inputStream, false, listOf(uuid)) } doReturn ImportResults(
                globalSettings = false,
                importedAccounts = listOf(AccountDescriptionPair(
                    original = account, imported = account, authorizationNeeded = false,
                    incomingPasswordNeeded = true, outgoingPasswordNeeded = false,
                    incomingServerName = "fixture", outgoingServerName = "fixture",
                )),
                erroneousAccounts = emptyList(),
            )
        }
        var failSave = true
        accountActivator.stub {
            on { saveAccountPasswords(accountId, "synthetic", null) } doAnswer {
                assertThat(viewModel.getUiModel().value!!.settingsList.single().importStatus)
                    .isEqualTo(ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED)
                if (failSave) error("Synthetic durable save failure")
                Unit
            }
            on { enableAccount(accountId) } doThrow IllegalStateException("Synthetic refresh failure")
        }

        viewModel.initialize()
        viewModel.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()
        viewModel.onImportButtonClicked()
        testScope.testScheduler.advanceUntilIdle()
        val model = viewModel.getUiModel().value!!
        val item = model.settingsList.single()
        val result = PasswordPromptResult(uuid, "synthetic", null)
        viewModel.onPasswordPromptResult(result)
        assertThat(item.importStatus).isEqualTo(ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED)
        assertThat(item.enabled).isFalse()
        testScope.testScheduler.advanceUntilIdle()

        assertThat(item.enabled).isTrue()
        assertThat(model.statusText).isEqualTo(StatusText.PASSWORD_SAVE_FAILURE)
        verify(accountActivator, never()).enableAccount(accountId)

        failSave = false
        viewModel.onPasswordPromptResult(result)
        testScope.testScheduler.advanceUntilIdle()
        verify(accountActivator).enableAccount(accountId)
        assertThat(item.importStatus).isEqualTo(ImportStatus.IMPORT_SUCCESS)
        assertThat(model.statusText).isEqualTo(StatusText.IMPORT_SUCCESS)
    }


    @Test
    fun `fresh ViewModel does not repeat interrupted import but retained ViewModel keeps its job`() = testScope.runTest {
        val uri = "content://fixture/interrupted".toUri()
        val inputStream = "".byteInputStream()
        contentResolver.stub { on { openInputStream(uri) } doReturn inputStream }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(true, emptyList())
            on { importSettings(inputStream, true, emptyList()) } doReturn ImportResults(
                globalSettings = true, importedAccounts = emptyList(), erroneousAccounts = emptyList(),
            )
        }
        viewModel.initialize()
        viewModel.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()
        viewModel.onImportButtonClicked()
        val state = Bundle().also(viewModel::saveInstanceState)

        val fresh = SettingsImportViewModel(
            contentResolver, settingsImporter, accountActivator,
            backgroundDispatcher = Dispatchers.Unconfined, logger = TestLogger(), viewModelScope = testScope,
        )
        fresh.initialize(state)
        val recovered = fresh.getUiModel().value!!
        assertThat(recovered.isImportProgressVisible).isFalse()
        assertThat(recovered.isPickDocumentButtonEnabled).isTrue()
        assertThat(recovered.isPickDocumentButtonVisible).isTrue()
        assertThat(recovered.statusText).isEqualTo(StatusText.IMPORT_INTERRUPTED)
        verify(settingsImporter, never()).importSettings(inputStream, true, emptyList())

        viewModel.initialize(state)
        assertThat(viewModel.getUiModel().value!!.isImportProgressVisible).isTrue()
        testScope.testScheduler.advanceUntilIdle()
        verify(settingsImporter).importSettings(inputStream, true, emptyList())
        assertThat(viewModel.getUiModel().value!!.statusText).isEqualTo(StatusText.IMPORT_SUCCESS)
    }

    @Test
    fun `fresh ViewModel offers new selection when settings read was interrupted`() {
        viewModel.initialize()
        viewModel.onDocumentPicked("content://fixture/interrupted-read".toUri())
        val state = Bundle().also(viewModel::saveInstanceState)
        val fresh = SettingsImportViewModel(
            contentResolver, settingsImporter, accountActivator,
            backgroundDispatcher = Dispatchers.Unconfined, logger = TestLogger(), viewModelScope = testScope,
        )

        fresh.initialize(state)

        val recovered = fresh.getUiModel().value!!
        assertThat(recovered.isLoadingProgressVisible).isFalse()
        assertThat(recovered.isPickDocumentButtonVisible).isTrue()
        assertThat(recovered.isPickDocumentButtonEnabled).isTrue()
        assertThat(recovered.statusText).isEqualTo(StatusText.IMPORT_READ_FAILURE)
    }


    @Test
    fun `fresh ViewModel can retry authorization required by a completed import`() {
        val uri = "content://fixture/authorization-required".toUri()
        val uuid = "12345678-1234-1234-1234-123456789abc"
        val account = AccountDescription(name = "Synthetic account", uuid = uuid)
        val inputStream = "".byteInputStream()
        contentResolver.stub { on { openInputStream(uri) } doReturn inputStream }
        settingsImporter.stub {
            on { getImportStreamContents(inputStream) } doReturn ImportContents(false, listOf(account))
            on { importSettings(inputStream, false, listOf(uuid)) } doReturn ImportResults(
                globalSettings = false,
                importedAccounts = listOf(AccountDescriptionPair(
                    original = account, imported = account, authorizationNeeded = true,
                    incomingPasswordNeeded = false, outgoingPasswordNeeded = false,
                    incomingServerName = "fixture", outgoingServerName = "fixture",
                )),
                erroneousAccounts = emptyList(),
            )
        }
        viewModel.initialize()
        viewModel.onDocumentPicked(uri)
        testScope.testScheduler.advanceUntilIdle()
        viewModel.onImportButtonClicked()
        testScope.testScheduler.advanceUntilIdle()
        val state = Bundle().also(viewModel::saveInstanceState)

        val fresh = SettingsImportViewModel(
            contentResolver, settingsImporter, accountActivator,
            backgroundDispatcher = Dispatchers.Unconfined, logger = TestLogger(), viewModelScope = testScope,
        )
        fresh.initialize(state)
        val item = fresh.getUiModel().value!!.settingsList.single()
        assertThat(item.enabled).isTrue()
        assertThat(item.importStatus).isEqualTo(ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED)
        val launched = mutableListOf<String>()
        val observer = Observer<Action> { action ->
            if (action is Action.StartAuthorization) launched += action.accountUuid
        }
        fresh.getActionEvents().observeForever(observer)
        try {
            fresh.onSettingsListItemClicked(0)
            fresh.onReturnAfterAuthorizationCanceled()
            fresh.onSettingsListItemClicked(0)
            assertThat(launched).isEqualTo(listOf(uuid, uuid))
            assertThat(item.importStatus).isEqualTo(ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED)
        } finally {
            fresh.getActionEvents().removeObserver(observer)
        }
    }

}
