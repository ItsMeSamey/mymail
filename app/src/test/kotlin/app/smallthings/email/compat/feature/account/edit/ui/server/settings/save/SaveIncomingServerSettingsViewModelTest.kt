package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.edit.domain.usecase.MailboxChangeRequiresNewAccountException
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Failure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import app.smallthings.email.feature.account.AccountIdFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test

class SaveIncomingServerSettingsViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `mailbox refusal shows a dedicated error and only navigates Back`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val testSubject = SaveIncomingServerSettingsViewModel(
                accountId = AccountIdFactory.create(),
                saveServerSettings = { _, _ -> throw MailboxChangeRequiresNewAccountException() },
            )
            val observed = mutableListOf<Effect>()
            backgroundScope.launch { testSubject.collectEffects { observed.add(it) } }
            runCurrent()

            testSubject.event(Event.SaveServerSettings)
            runCurrent()

            assertThat(testSubject.state.value.error).isEqualTo(Failure.MailboxChangeRequiresNewAccount)
            assertThat(testSubject.state.value.isLoading).isEqualTo(false)
            assertThat(observed).isEmpty()

            testSubject.event(Event.OnBackClicked)
            runCurrent()
            assertThat(observed).containsExactly(Effect.NavigateBack)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `should set is incoming to true`() {
        val testSubject = SaveIncomingServerSettingsViewModel(
            accountId = AccountIdFactory.create(),
            saveServerSettings = { _, _ -> },
        )

        assertThat(testSubject.isIncoming).isTrue()
    }
}
