package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Application
import android.content.ContentResolver
import androidx.core.net.toUri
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
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import org.mockito.Mockito.mockingDetails
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SettingsImportViewModelTest {
    private val testScope = TestScope()
    private val contentResolver = mock<ContentResolver>()
    private val settingsImporter = mock<SettingsImporter>()
    private val accountActivator = mock<AccountActivator>()
    private val viewModel = SettingsImportViewModel(
        contentResolver = contentResolver,
        settingsImporter = settingsImporter,
        accountActivator = accountActivator,
        backgroundDispatcher = Dispatchers.Unconfined,
        viewModelScope = testScope,
        logger = TestLogger(),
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
}
