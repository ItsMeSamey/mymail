package app.smallthings.email.legacy.ui.settings

import androidx.lifecycle.viewModelScope
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import java.util.concurrent.Executor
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
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Test
    fun `submitted moves persist in order after settings closes`() = runTest {
        val firstId = AccountIdFactory.create()
        val secondId = AccountIdFactory.create()
        val manager = mock<LegacyAccountManager>()
        whenever(manager.observeAll()).thenReturn(flowOf(emptyList()))
        val pending = ArrayDeque<Runnable>()
        val executor = Executor { pending.addLast(it) }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val model = SettingsViewModel(manager, executor)
        try {
            model.moveAccount(firstId, 2)
            model.moveAccount(secondId, 0)
            model.viewModelScope.cancel()
            verify(manager).observeAll()
            verifyNoMoreInteractions(manager)
            while (pending.isNotEmpty()) pending.removeFirst().run()

            inOrder(manager) {
                verify(manager).moveAccount(firstId, 2)
                verify(manager).moveAccount(secondId, 0)
            }
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
