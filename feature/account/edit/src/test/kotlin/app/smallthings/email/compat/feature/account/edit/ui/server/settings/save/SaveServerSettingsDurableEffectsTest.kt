package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SaveServerSettingsDurableEffectsTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `background completion reaches replacement observer once without restarting save`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        val testSubject = SaveViewModel { _, _ ->
            writes++
            gate.await()
        }
        testSubject.event(Event.SaveServerSettings)
        runCurrent()
        assertThat(writes).isEqualTo(1)

        // A stopped or detached screen has no active effect observer. Saving still completes.
        gate.complete(Unit)
        advanceUntilIdle()
        val received = mutableListOf<Effect>()
        val recreatedScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            testSubject.collectEffects { received += it }
        }
        runCurrent()
        assertThat(received).isEqualTo(listOf(Effect.NavigateNext))

        // Another STOP/START or view recreation must not replay the acknowledged navigation.
        recreatedScreen.cancel()
        val resumedScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            testSubject.collectEffects { received += it }
        }
        testSubject.event(Event.SaveServerSettings)
        advanceUntilIdle()
        assertThat(writes).isEqualTo(1)
        assertThat(received).isEqualTo(listOf(Effect.NavigateNext))
        resumedScreen.cancel()
    }

    @Test
    fun `explicit new edit generation can save again`() = runTest(dispatcher) {
        var writes = 0
        val save = AccountEditDomainContract.UseCase.SaveServerSettings { _, _ -> writes++ }
        val previousGeneration = SaveViewModel(save)
        previousGeneration.event(Event.SaveServerSettings)
        advanceUntilIdle()

        val newGeneration = SaveViewModel(save)
        newGeneration.event(Event.SaveServerSettings)
        advanceUntilIdle()
        val received = mutableListOf<Effect>()
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            newGeneration.collectEffects { received += it }
        }
        runCurrent()
        assertThat(writes).isEqualTo(2)
        assertThat(received).isEqualTo(listOf(Effect.NavigateNext))
        observer.cancel()
    }

    private class SaveViewModel(
        save: AccountEditDomainContract.UseCase.SaveServerSettings,
    ) : BaseSaveServerSettingsViewModel(
        accountId = AccountIdFactory.create(),
        isIncoming = true,
        saveServerSettings = save,
    )
}
