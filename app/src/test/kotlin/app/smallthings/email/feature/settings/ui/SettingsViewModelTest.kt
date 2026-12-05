package app.smallthings.email.legacy.ui.settings

import androidx.lifecycle.viewModelScope
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.legacy.UiFakeLegacyAccount
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Test
    fun `moves use the displayed account order across unfinished accounts and reject stale requests`() {
        val first = UiFakeLegacyAccount.create(name = "First").copy(isFinishedSetup = true)
        val unfinished = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = "Draft")
        val last = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = "Last").copy(isFinishedSetup = true)
        val manager = FakeLegacyAccountManager(listOf(unfinished, first, last))
        val original = listOf(first.id, last.id)

        manager.moveVisibleAccount(first.id, 1, original)
        assertEquals(listOf(unfinished.id, last.id, first.id), manager.findAll().map { it.id })
        manager.moveVisibleAccount(last.id, 1, original)
        assertEquals(listOf(unfinished.id, last.id, first.id), manager.findAll().map { it.id })
    }

    @Test
    fun `submitted moves persist in order after settings closes`() = runTest {
        val firstId = AccountIdFactory.create()
        val secondId = AccountIdFactory.create()
        val shown = listOf(firstId, secondId)
        val manager = mock<LegacyAccountManager>()
        whenever(manager.observeAll()).thenReturn(flowOf(emptyList()))
        val pending = ArrayDeque<Runnable>()
        val executor = Executor { pending.addLast(it) }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val model = SettingsViewModel(manager, executor)
        try {
            model.moveAccount(firstId, 1, shown)
            model.moveAccount(secondId, 0, shown)
            model.viewModelScope.cancel()
            verify(manager).observeAll()
            verifyNoMoreInteractions(manager)
            while (pending.isNotEmpty()) pending.removeFirst().run()

            inOrder(manager) {
                verify(manager).moveVisibleAccount(firstId, 1, shown)
                verify(manager).moveVisibleAccount(secondId, 0, shown)
            }
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
