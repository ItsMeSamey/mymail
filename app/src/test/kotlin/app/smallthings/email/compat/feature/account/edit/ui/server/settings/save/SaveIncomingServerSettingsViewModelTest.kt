package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.edit.domain.usecase.MailboxChangeRequiresNewAccountException
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Failure
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.State
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.feature.account.AccountIdFactory
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeRichTextView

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

class SaveOutgoingServerSettingsViewModelTest {

    @Test
    fun `should set is incoming to true`() {
        val testSubject = SaveOutgoingServerSettingsViewModel(
            accountId = AccountIdFactory.create(),
            saveServerSettings = { _, _ -> },
        )

        assertThat(testSubject.isIncoming).isFalse()
    }
}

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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SaveServerSettingsScreenKtTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun `saving cannot navigate back until a failure allows recovery`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val viewModel = RecordingViewModel()
        val screen = SaveServerSettingsScreen(
            context = activity,
            lifecycleOwner = activity,
            title = "Incoming server",
            onNext = {},
            onBack = {},
            viewModel = viewModel,
        )
        activity.setContentView(screen)
        assertThat(screen.isAttachedToWindow).isTrue()
        val title = descendants(screen).filterIsInstance<NativeRichTextView>().single { it.isAccessibilityHeading }
        val toolbar = title.parent as android.view.ViewGroup
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertThat(title.measuredWidth > 0).isTrue()
        val back = descendants(screen).filterIsInstance<MaterialActionButton>().single()
        val up = descendants(toolbar).filterIsInstance<NativeToolbarBackAction>().single()
        dispatchUntil { Event.SaveServerSettings in viewModel.events }
        assertThat(back.isEnabled).isFalse()
        assertThat(up.isEnabled).isFalse()
        back.performClick()
        up.performClick()
        assertThat(Event.OnBackClicked in viewModel.events).isFalse()

        viewModel.state.value = State(isLoading = false, error = Failure.SaveServerSettingsFailed("test"))
        dispatchUntil { back.isEnabled && up.isEnabled }
        assertThat(back.isEnabled).isTrue()
        back.performClick()
        assertThat(viewModel.events).contains(Event.OnBackClicked)
        viewModel.events.clear()
        up.performClick()
        assertThat(viewModel.events).contains(Event.OnBackClicked)
        controller.pause().stop().destroy()
    }

    private fun dispatchUntil(condition: () -> Boolean) {
        // Native status animation can keep scheduling frames. Wait only for the observed binding.
        repeat(32) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).runOneTask()
        }
        assertThat(condition()).isTrue()
    }

    private class RecordingViewModel : SaveServerSettingsContract.ViewModel {
        override val isIncoming = true
        override val state = MutableStateFlow(State())
        override val effect = MutableSharedFlow<Effect>()
        val events = mutableListOf<Event>()
        override fun event(event: Event) { events += event }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}

class SaveServerSettingsStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                error = null,
                isLoading = true,
            ),
        )
    }
}
