package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.eventStateTest
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.input.StringInputField

class DisplayOptionsViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    private val accountOwnerNameProvider = FakeAccountOwnerNameProvider()
    private val testSubject = DisplayOptionsViewModel(
        validator = FakeDisplayOptionsValidator(),
        accountStateRepository = InMemoryAccountStateRepository(),
        accountOwnerNameProvider = accountOwnerNameProvider,
    )

    @Test
    fun `should change state when OnAccountNameChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnAccountNameChanged("accountName"),
            expectedState = State(accountName = StringInputField(value = "accountName")),
        )
    }

    @Test
    fun `should change state when OnDisplayNameChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnDisplayNameChanged("displayName"),
            expectedState = State(displayName = StringInputField(value = "displayName")),
        )
    }

    @Test
    fun `should change state when OnEmailSignatureChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnEmailSignatureChanged("emailSignature"),
            expectedState = State(emailSignature = StringInputField(value = "emailSignature")),
        )
    }

    @Test
    fun `should change state and emit NavigateNext effect when OnNextClicked event received and input valid`() =
        runMviTest {
            val viewModel = testSubject
            val turbines = turbinesWithInitialStateCheck(viewModel, State())

            viewModel.event(Event.OnNextClicked)

            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(
                State(
                    accountName = StringInputField(value = "", isValid = true),
                    displayName = StringInputField(value = "", isValid = true),
                    emailSignature = StringInputField(value = "", isValid = true),
                ),
            )

            assertThat(turbines.effectTurbine.awaitItem()).isEqualTo(Effect.NavigateNext)
        }

    @Test
    fun `should change state and not emit effect when OnNextClicked event received and input invalid`() =
        runMviTest {
            val viewModel = DisplayOptionsViewModel(
                validator = FakeDisplayOptionsValidator(
                    accountNameAnswer = Outcome.Failure(TestError),
                ),
                accountStateRepository = InMemoryAccountStateRepository(),
                accountOwnerNameProvider = accountOwnerNameProvider,
            )
            val turbines = turbinesWithInitialStateCheck(viewModel, State())

            viewModel.event(Event.OnNextClicked)

            assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(
                State(
                    accountName = StringInputField(value = "", error = TestError, isValid = false),
                    displayName = StringInputField(value = "", isValid = true),
                    emailSignature = StringInputField(value = "", isValid = true),
                ),
            )
        }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val viewModel = testSubject
        val turbines = turbinesWithInitialStateCheck(viewModel, State())

        viewModel.event(Event.OnBackClicked)

        assertThat(turbines.effectTurbine.awaitItem()).isEqualTo(Effect.NavigateBack)
    }

    @Test
    fun `should set owner name when LoadAccountState event received`() = runMviTest {
        accountOwnerNameProvider.ownerName = "Alice Example"
        val viewModel = testSubject
        val turbines = turbinesWithInitialStateCheck(viewModel, State())

        viewModel.event(Event.LoadAccountState)

        assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(
            State(displayName = StringInputField("Alice Example")),
        )
    }

    @Test
    fun `late owner suggestion changes only the untouched name not other live editors`() = runMviTest {
        val name = CompletableDeferred<String?>()
        val vm = DisplayOptionsViewModel(DisplayOptionsValidator(), InMemoryAccountStateRepository(), { name.await() })
        vm.event(Event.LoadAccountState)
        vm.event(Event.OnAccountNameChanged("Work"))
        vm.event(Event.OnEmailSignatureChanged("Typed signature"))
        val edited = vm.state.value
        name.complete("Suggested owner")
        kotlin.test.assertSame(edited.accountName, vm.state.value.accountName)
        kotlin.test.assertSame(edited.emailSignature, vm.state.value.emailSignature)
        assertThat(vm.state.value.displayName.value).isEqualTo("Suggested owner")
    }

    @Test
    fun `explicitly cleared name is not repopulated by a late suggestion`() = runMviTest {
        val name = CompletableDeferred<String?>()
        val vm = DisplayOptionsViewModel(DisplayOptionsValidator(), InMemoryAccountStateRepository(), { name.await() })
        vm.event(Event.LoadAccountState)
        vm.event(Event.OnDisplayNameChanged("Hand typed"))
        vm.event(Event.OnDisplayNameChanged(""))
        vm.event(Event.OnNextClicked)
        val edited = vm.state.value
        name.complete("Suggested owner")
        kotlin.test.assertSame(edited, vm.state.value)
        assertThat(vm.state.value.displayName.value).isEqualTo("")
    }

    @Test
    fun `leaving display options retires the outstanding suggestion`() = runMviTest {
        val name = CompletableDeferred<String?>()
        val vm = DisplayOptionsViewModel(DisplayOptionsValidator(), InMemoryAccountStateRepository(), { name.await() })
        vm.event(Event.LoadAccountState)
        vm.event(Event.OnBackClicked)
        name.complete("Suggested owner")
        assertThat(vm.state.value.displayName.value).isEqualTo("")
    }

    @Test
    fun `unavailable default owner does not prevent manual entry`() = runMviTest {
        val vm = DisplayOptionsViewModel(DisplayOptionsValidator(), InMemoryAccountStateRepository(), {
            throw IllegalStateException("No default owner available")
        })
        vm.event(Event.LoadAccountState)
        vm.event(Event.OnDisplayNameChanged("Typed name"))
        assertThat(vm.state.value.displayName.value).isEqualTo("Typed name")
    }

    @Test
    fun `existing display name skips suggestion lookup`() = runMviTest {
        val original = State(displayName = StringInputField("Restored"))
        val vm = DisplayOptionsViewModel(DisplayOptionsValidator(), InMemoryAccountStateRepository(), {
            throw AssertionError("Already has a name")
        }, original)
        vm.event(Event.LoadAccountState)
        kotlin.test.assertSame(original, vm.state.value)
    }

    private object TestError : ValidationError
}
