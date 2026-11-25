package app.smallthings.email.legacy.ui.settings.export

import android.net.Uri
import android.os.Bundle
import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.legacy.preferences.SettingsExporter
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsExportViewModelTest {

    private val accountManager = mock<LegacyAccountManager>()
    private val settingsExporter = mock<SettingsExporter>()
    private val logger = mock<Logger>()

    private val contentUri = mock<Uri>()

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var viewModel: SettingsExportViewModel

    private val fakeRealtimeMeasurer = RealtimeMeasurer { block ->
        block()
        0L
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        whenever(accountManager.findAll()).thenReturn(emptyList())
        whenever(settingsExporter.generateDatedExportFileName())
            .thenReturn("settings-export.k9s")

        viewModel = createViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() = SettingsExportViewModel(
        accountManager = accountManager,
        settingsExporter = settingsExporter,
        logger = logger,
        realtimeMeasurer = fakeRealtimeMeasurer,
        ioDispatcher = testDispatcher,
    )

    @Test
    fun `initial state loads general settings`() = runTest(testDispatcher) {
        advanceUntilIdle()

        val state = viewModel.state.value

        assertThat(state.settingsList).isEqualTo(
            listOf(SettingsListItem.GeneralSettings()),
        )
        assertThat(state.isSettingsListEnabled).isTrue()
        assertThat(state.exportButtonState).isEqualTo(ButtonState.ENABLED)
        assertThat(state.isShareButtonVisible).isFalse()
        assertThat(state.isProgressVisible).isFalse()
        assertThat(state.statusText).isEqualTo(StatusText.HIDDEN)
    }

    @Test
    fun `selection change updates general settings selection`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            val generalSettings = viewModel.state.value.settingsList
                .filterIsInstance<SettingsListItem.GeneralSettings>()
                .single()

            viewModel.event(
                SettingsExportContract.Event.OnSettingsItemSelectionChange(
                    itemId = generalSettings.stableId,
                    isSelected = false,
                ),
            )

            val updatedItem = viewModel.state.value.settingsList
                .filterIsInstance<SettingsListItem.GeneralSettings>()
                .single()

            assertThat(updatedItem.selected).isFalse()
        }

    @Test
    fun `selection change with unknown item id does not update list`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            val originalList = viewModel.state.value.settingsList

            viewModel.event(
                SettingsExportContract.Event.OnSettingsItemSelectionChange(
                    itemId = "unknown-item",
                    isSelected = true,
                ),
            )

            assertThat(viewModel.state.value.settingsList)
                .isEqualTo(originalList)
        }

    @Test
    fun `export click disables button and emits pick document effect`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            viewModel.effect.test {
                viewModel.event(SettingsExportContract.Event.OnExportClick)

                assertThat(awaitItem()).isEqualTo(
                    SettingsExportContract.Effect.PickDocument(
                        fileNameSuggestion = "settings-export.k9s",
                        mimeType = "application/octet-stream",
                    ),
                )

                cancelAndIgnoreRemainingEvents()
            }

            assertThat(viewModel.state.value.exportButtonState)
                .isEqualTo(ButtonState.DISABLED)
        }

    @Test
    fun `export excludes general settings when deselected`() = runTest(testDispatcher) {
        val selected = account(1, FIRST_ACCOUNT)
        whenever(accountManager.findAll()).thenReturn(listOf(selected))
        advanceUntilIdle()
        select("general", false)

        selectDestination()
        advanceUntilIdle()

        verify(settingsExporter).exportToUri(false, setOf(FIRST_ACCOUNT), contentUri)
    }

    @Test
    fun `restored picker writes only the original selected account`() = runTest(testDispatcher) {
        val selected = account(1, FIRST_ACCOUNT)
        val sibling = account(2, SECOND_ACCOUNT)
        whenever(accountManager.findAll()).thenReturn(listOf(selected, sibling))
        advanceUntilIdle()
        select("general", false)
        select("2", false)
        viewModel.event(SettingsExportContract.Event.OnExportClick)
        viewModel.onDocumentPickerLaunched()
        select("2", true)

        val savedState = createSavedStateBundle()
        viewModel.saveInstanceState(savedState)
        val newcomer = account(3, THIRD_ACCOUNT)
        whenever(accountManager.findAll()).thenReturn(listOf(selected, sibling, newcomer))
        val recreated = createViewModel()
        recreated.initializeFromSavedState(savedState)
        // The picker result can arrive before the fresh account list loads.
        recreated.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        recreated.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        advanceUntilIdle()

        verify(settingsExporter, times(1)).exportToUri(any(), any(), any())
        verify(settingsExporter).exportToUri(false, setOf(FIRST_ACCOUNT), contentUri)
        assertThat(recreated.state.value.statusText).isEqualTo(StatusText.EXPORT_SUCCESS)
        assertThat(recreated.state.value.settingsList.filter { it.selected }.map { it.stableId }).isEqualTo(listOf("1"))
    }

    @Test
    fun `premature picker result and cancellation do not consume a new export plan`() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.event(SettingsExportContract.Event.OnExportClick)
        viewModel.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        viewModel.event(SettingsExportContract.Event.OnDocumentPickCanceled)
        advanceUntilIdle()
        verify(settingsExporter, never()).exportToUri(any(), any(), any())
        assertThat(viewModel.state.value.exportButtonState).isEqualTo(ButtonState.DISABLED)

        viewModel.onDocumentPickerLaunched()
        viewModel.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        advanceUntilIdle()
        verify(settingsExporter).exportToUri(true, emptySet(), contentUri)
    }

    @Test
    fun `document result without an admitted plan is ignored after recreation`() = runTest(testDispatcher) {
        val savedState = createSavedStateBundle()
        savedState.putString("exportButton", ButtonState.DISABLED.name)
        val recreated = createViewModel()
        recreated.initializeFromSavedState(savedState)
        advanceUntilIdle()

        recreated.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        advanceUntilIdle()

        verify(settingsExporter, never()).exportToUri(any(), any(), any())
        assertThat(recreated.state.value.exportButtonState).isEqualTo(ButtonState.ENABLED)
        assertThat(recreated.state.value.isShareButtonVisible).isFalse()
    }

    @Test
    fun `canceled restored picker preserves selection for an explicit retry`() = runTest(testDispatcher) {
        val selected = account(1, FIRST_ACCOUNT)
        val sibling = account(2, SECOND_ACCOUNT)
        whenever(accountManager.findAll()).thenReturn(listOf(selected, sibling))
        advanceUntilIdle()
        select("general", false)
        select("2", false)
        viewModel.event(SettingsExportContract.Event.OnExportClick)
        viewModel.onDocumentPickerLaunched()

        val savedState = createSavedStateBundle()
        viewModel.saveInstanceState(savedState)
        val recreated = createViewModel()
        recreated.initializeFromSavedState(savedState)
        recreated.event(SettingsExportContract.Event.OnDocumentPickCanceled)
        advanceUntilIdle()

        assertThat(recreated.state.value.settingsList.filter { it.selected }.map { it.stableId }).isEqualTo(listOf("1"))
        assertThat(recreated.state.value.exportButtonState).isEqualTo(ButtonState.ENABLED)
        recreated.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        advanceUntilIdle()
        verify(settingsExporter, never()).exportToUri(any(), any(), any())

        recreated.event(SettingsExportContract.Event.OnExportClick)
        recreated.onDocumentPickerLaunched()
        recreated.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
        advanceUntilIdle()
        verify(settingsExporter).exportToUri(false, setOf(FIRST_ACCOUNT), contentUri)
    }

    @Test
    fun `document pick cancellation restores initial state`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            viewModel.event(SettingsExportContract.Event.OnExportClick)
            viewModel.onDocumentPickerLaunched()
            viewModel.event(SettingsExportContract.Event.OnDocumentPickCanceled)

            val state = viewModel.state.value

            assertThat(state.exportButtonState).isEqualTo(ButtonState.ENABLED)
            assertThat(state.isSettingsListEnabled).isTrue()
            assertThat(state.isProgressVisible).isFalse()
            assertThat(state.isShareButtonVisible).isFalse()
        }

    @Test
    fun `document picked immediately shows progress state`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            selectDestination()

            val state = viewModel.state.value

            assertThat(state.isProgressVisible).isTrue()
            assertThat(state.isSettingsListEnabled).isFalse()
            assertThat(state.isShareButtonVisible).isFalse()
            assertThat(state.exportButtonState)
                .isEqualTo(ButtonState.INVISIBLE)
            assertThat(state.statusText).isEqualTo(StatusText.PROGRESS)
        }

    @Test
    fun `successful export updates state and calls exporter`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            selectDestination()

            advanceUntilIdle()

            val state = viewModel.state.value

            assertThat(state.isProgressVisible).isFalse()
            assertThat(state.isSettingsListEnabled).isTrue()
            assertThat(state.isShareButtonVisible).isTrue()
            assertThat(state.exportButtonState).isEqualTo(ButtonState.GONE)
            assertThat(state.statusText).isEqualTo(StatusText.EXPORT_SUCCESS)

            verify(settingsExporter).exportToUri(
                includeGlobals = true,
                accountUuids = emptySet(),
                uri = contentUri,
            )
        }

    @Test
    fun `export failure leaves the selected scope available for explicit retry`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            whenever(
                settingsExporter.exportToUri(
                    any(),
                    any(),
                    any(),
                ),
            ).thenThrow(IllegalStateException("Export failed"))

            selectDestination()

            advanceUntilIdle()

            val state = viewModel.state.value

            assertThat(state.isProgressVisible).isFalse()
            assertThat(state.isSettingsListEnabled).isTrue()
            assertThat(state.isShareButtonVisible).isFalse()
            assertThat(state.exportButtonState).isEqualTo(ButtonState.ENABLED)
            assertThat(state.statusText).isEqualTo(StatusText.EXPORT_FAILURE)

            verify(settingsExporter).exportToUri(
                includeGlobals = true,
                accountUuids = emptySet(),
                uri = contentUri,
            )
        }

    @Test
    fun `share click emits no effect before document is picked`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            viewModel.effect.test {
                viewModel.event(SettingsExportContract.Event.OnShareClick)

                expectNoEvents()
            }
        }

    @Test
    fun `share click emits share effect after export`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            selectDestination()

            advanceUntilIdle()

            viewModel.effect.test {
                viewModel.event(SettingsExportContract.Event.OnShareClick)

                assertThat(awaitItem()).isEqualTo(
                    SettingsExportContract.Effect.ShareDocument(
                        contentUri = contentUri,
                        mimeType = "application/octet-stream",
                    ),
                )

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `share click emits no effect after export failure`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            whenever(
                settingsExporter.exportToUri(
                    any(),
                    any(),
                    any(),
                ),
            ).thenThrow(IllegalStateException("Export failed"))

            selectDestination()

            advanceUntilIdle()

            viewModel.effect.test {
                viewModel.event(SettingsExportContract.Event.OnShareClick)

                expectNoEvents()
            }
        }

    @Test
    fun `fresh instance recovers interrupted export while retained instance keeps running`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            selectDestination()

            val savedState = createSavedStateBundle()
            viewModel.saveInstanceState(savedState)

            val restoredViewModel = createViewModel()
            advanceUntilIdle()

            restoredViewModel.initializeFromSavedState(savedState)

            val restoredState = restoredViewModel.state.value

            assertThat(restoredState.isProgressVisible).isFalse()
            assertThat(restoredState.isSettingsListEnabled).isTrue()
            assertThat(restoredState.isShareButtonVisible).isFalse()
            assertThat(restoredState.exportButtonState).isEqualTo(ButtonState.ENABLED)
            assertThat(restoredState.statusText).isEqualTo(StatusText.EXPORT_FAILURE)

            viewModel.initializeFromSavedState(savedState)
            assertThat(viewModel.state.value.statusText).isEqualTo(StatusText.EXPORT_SUCCESS)
            verify(settingsExporter, times(1)).exportToUri(any(), any(), any())
        }

    @Test
    fun `restored content uri is available for sharing`() =
        runTest(testDispatcher) {
            advanceUntilIdle()

            selectDestination()
            advanceUntilIdle()

            val savedState = createSavedStateBundle()
            viewModel.saveInstanceState(savedState)

            val restoredViewModel = createViewModel()
            advanceUntilIdle()

            restoredViewModel.initializeFromSavedState(savedState)

            restoredViewModel.effect.test {
                restoredViewModel.event(
                    SettingsExportContract.Event.OnShareClick,
                )

                assertThat(awaitItem()).isEqualTo(
                    SettingsExportContract.Effect.ShareDocument(
                        contentUri = contentUri,
                        mimeType = "application/octet-stream",
                    ),
                )

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `document picker effect waits for a replacement screen and is not replayed`() = runTest(testDispatcher) {
        advanceUntilIdle()
        viewModel.event(SettingsExportContract.Event.OnExportClick)
        advanceUntilIdle()
        val received = mutableListOf<SettingsExportContract.Effect>()
        val firstScreen = backgroundScope.launch { viewModel.collectEffects { received += it } }
        runCurrent()
        assertThat(received).isEqualTo(listOf(SettingsExportContract.Effect.PickDocument(
            fileNameSuggestion = "settings-export.k9s",
            mimeType = "application/octet-stream",
        )))
        firstScreen.cancelAndJoin()
        backgroundScope.launch { viewModel.collectEffects { received += it } }
        runCurrent()
        assertThat(received.size).isEqualTo(1)
    }

    private fun selectDestination() {
        viewModel.event(SettingsExportContract.Event.OnExportClick)
        viewModel.onDocumentPickerLaunched()
        viewModel.event(SettingsExportContract.Event.OnDocumentPicked(contentUri))
    }

    private fun select(id: String, selected: Boolean) {
        viewModel.event(SettingsExportContract.Event.OnSettingsItemSelectionChange(id, selected))
    }

    private fun account(number: Int, uuid: String): LegacyAccount {
        val id = AccountIdFactory.of(uuid)
        val profile = mock<ProfileDto>()
        whenever(profile.name).thenReturn("Synthetic account $number")
        return mock<LegacyAccount>().also {
            whenever(it.id).thenReturn(id)
            whenever(it.accountNumber).thenReturn(number)
            whenever(it.profile).thenReturn(profile)
            whenever(it.email).thenReturn("synthetic-$number@example.invalid")
        }
    }

    private fun createSavedStateBundle(): Bundle {
        val values = mutableMapOf<String, Any?>()

        return mock {
            on { putBoolean(any(), any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] =
                    invocation.getArgument<Boolean>(1)
                null
            }

            on { putString(any(), any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] =
                    invocation.getArgument<String?>(1)
                null
            }

            on { putParcelable(any<String>(), any<Uri>()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] =
                    invocation.getArgument<Uri>(1)
                null
            }

            on { getString(any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] as? String
            }

            on { putStringArrayList(any(), any<ArrayList<String>>()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] = invocation.getArgument<ArrayList<String>>(1)
                null
            }

            on { getStringArrayList(any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] as? ArrayList<*>
            }

            on { getBoolean(any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] as? Boolean ?: false
            }

            on { getString(any(), any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] as? String
                    ?: invocation.getArgument<String>(1)
            }

            on { getParcelable<Uri>(any()) }.thenAnswer { invocation ->
                values[invocation.getArgument<String>(0)] as? Uri
            }
        }
    }
    private companion object {
        const val FIRST_ACCOUNT = "00000000-0000-0000-0000-000000000001"
        const val SECOND_ACCOUNT = "00000000-0000-0000-0000-000000000002"
        const val THIRD_ACCOUNT = "00000000-0000-0000-0000-000000000003"
    }

}
