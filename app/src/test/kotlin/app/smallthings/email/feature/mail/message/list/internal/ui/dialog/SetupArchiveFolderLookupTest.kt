package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.message.list.domain.AccountFolderError
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class SetupArchiveFolderLookupTest {
    @Test
    fun lateFolderLookupDoesNotReplaceCreateStage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val settings = GeneralSettings(platformConfigProvider = mock())
            val manager = mock<GeneralSettingsManager> { on { getConfig() } doReturn settings }
            for (fails in listOf(false, true)) {
                val gate = CompletableDeferred<Unit>()
                val result = CompletableDeferred<Outcome<List<RemoteFolder>, AccountFolderError>>()
                val vm = SetupArchiveFolderDialogViewModel(
                    accountId = AccountIdFactory.create(),
                    logger = mock(),
                    getAccountFolders = {
                        gate.complete(Unit)
                        result.await()
                    },
                    createArchiveFolder = mock(),
                    setArchiveFolder = mock(),
                    resourceManager = mock(),
                    generalSettingsManager = manager,
                )
                vm.event(Event.MoveNext)
                runCurrent()
                assertThat(gate.isCompleted).isEqualTo(true)
                assertThat(vm.state.value).isEqualTo(State.ChooseArchiveFolder(isLoadingFolders = true))
                vm.event(Event.MoveNext)
                val create = State.CreateArchiveFolder(folderName = "")
                assertThat(vm.state.value).isEqualTo(create)
                if (fails) {
                    result.complete(Outcome.failure(AccountFolderError(Exception("lookup failed"))))
                } else {
                    result.complete(Outcome.success(emptyList()))
                }
                runCurrent()
                assertThat(vm.state.value).isEqualTo(create)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
