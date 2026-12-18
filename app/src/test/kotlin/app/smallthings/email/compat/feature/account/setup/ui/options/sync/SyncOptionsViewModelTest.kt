package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.assertThatAndEffectTurbineConsumed
import app.smallthings.email.core.android.testing.mvi.eventStateTest
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck

class SyncOptionsViewModelTest {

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

    private val intervals = listOf(-1, 15, 30, 60, 120, 180, 360, 720, 1440)
    private val testSubject = SyncOptionsViewModel(
        accountStateRepository = InMemoryAccountStateRepository(),
        intervals = intervals,
    )

    @Test
    fun `should change state when OnCheckFrequencyChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = AccountSyncOptions(),
            event = Event.OnCheckFrequencyChanged(720),
            expectedState = AccountSyncOptions(checkFrequencyInMinutes = 720),
        )
    }

    @Test
    fun `should change state when OnShowNotificationChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = AccountSyncOptions(),
            event = Event.OnShowNotificationChanged(false),
            expectedState = AccountSyncOptions(showNotification = false),
        )
    }

    @Test
    fun `should store state and emit NavigateNext effect when OnNextClicked event received and input valid`() =
        runMviTest {
            val accountStateRepository = InMemoryAccountStateRepository()
            val initialState = AccountSyncOptions(
                checkFrequencyInMinutes = 60,
                showNotification = true,
            )
            accountStateRepository.setSyncOptions(initialState)
            val viewModel = SyncOptionsViewModel(
                accountStateRepository = accountStateRepository,
                intervals = intervals,
            )
            val turbines = turbinesWithInitialStateCheck(
                viewModel = viewModel,
                initialState = initialState,
            )

            viewModel.event(Event.OnNextClicked)

            turbines.assertThatAndEffectTurbineConsumed {
                isEqualTo(Effect.NavigateNext)
            }

            assertThat(accountStateRepository.getState()).isEqualTo(
                AccountState(
                    syncOptions = AccountSyncOptions(
                        checkFrequencyInMinutes = 60,
                        showNotification = true,
                    ),
                ),
            )
        }

    @Test
    fun `restored choice and notification remain the same object through submit`() {
        for (minutes in intervals) {
            val repository = InMemoryAccountStateRepository()
            val original = AccountSyncOptions(minutes, false)
            repository.setSyncOptions(original)
            val vm = SyncOptionsViewModel(repository, intervals)
            kotlin.test.assertSame(original, vm.state.value)
            vm.event(Event.OnCheckFrequencyChanged(61)) // not offered by this chooser
            vm.event(Event.OnNextClicked)
            kotlin.test.assertSame(original, repository.getState().syncOptions)
        }
    }

    @Test
    fun `unsupported stored minutes use the default without enabling notifications`() {
        val repository = InMemoryAccountStateRepository()
        repository.setSyncOptions(AccountSyncOptions(61, false))
        val vm = SyncOptionsViewModel(repository, intervals)
        assertThat(vm.state.value).isEqualTo(AccountSyncOptions(15, false))
        assertThat(repository.getState().syncOptions).isEqualTo(AccountSyncOptions(61, false))
        vm.event(Event.OnBackClicked)
        assertThat(repository.getState().syncOptions).isEqualTo(AccountSyncOptions(61, false))
        vm.event(Event.OnNextClicked)
        kotlin.test.assertSame(vm.state.value, repository.getState().syncOptions)
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val viewModel = testSubject
        val turbines = turbinesWithInitialStateCheck(viewModel, AccountSyncOptions())

        viewModel.event(Event.OnBackClicked)

        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.NavigateBack)
    }
}
