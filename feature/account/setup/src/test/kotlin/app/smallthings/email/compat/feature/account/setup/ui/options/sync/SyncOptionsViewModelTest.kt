package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailCheckFrequency
import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailDisplayCount
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.State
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

    private val testSubject = SyncOptionsViewModel(
        accountStateRepository = InMemoryAccountStateRepository(),
    )

    @Test
    fun `should change state when OnCheckFrequencyChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnCheckFrequencyChanged(EmailCheckFrequency.EVERY_12_HOURS),
            expectedState = State(checkFrequency = EmailCheckFrequency.EVERY_12_HOURS),
        )
    }

    @Test
    fun `should change state when OnMessageDisplayCountChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnMessageDisplayCountChanged(EmailDisplayCount.MESSAGES_1000),
            expectedState = State(messageDisplayCount = EmailDisplayCount.MESSAGES_1000),
        )
    }

    @Test
    fun `should change state when OnShowNotificationChanged event is received`() = runMviTest {
        eventStateTest(
            viewModel = testSubject,
            initialState = State(),
            event = Event.OnShowNotificationChanged(false),
            expectedState = State(showNotification = false),
        )
    }

    @Test
    fun `should store state and emit NavigateNext effect when OnNextClicked event received and input valid`() =
        runMviTest {
            val accountStateRepository = InMemoryAccountStateRepository()
            val initialState = State(
                checkFrequency = EmailCheckFrequency.EVERY_HOUR,
                messageDisplayCount = EmailDisplayCount.MESSAGES_1000,
                showNotification = true,
            )
            val viewModel = SyncOptionsViewModel(
                accountStateRepository = accountStateRepository,
                initialState = initialState,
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
                        messageDisplayCount = 1000,
                        showNotification = true,
                    ),
                ),
            )
        }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val viewModel = testSubject
        val turbines = turbinesWithInitialStateCheck(viewModel, State())

        viewModel.event(Event.OnBackClicked)

        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.NavigateBack)
    }
}
