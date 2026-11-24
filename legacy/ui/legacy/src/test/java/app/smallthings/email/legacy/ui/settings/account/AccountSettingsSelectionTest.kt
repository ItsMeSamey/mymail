package app.smallthings.email.legacy.ui.settings.account

import androidx.lifecycle.viewModelScope
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mailstore.SpecialFolderSelectionStrategy
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class AccountSettingsSelectionTest {
    @Test
    fun `switching to a delayed account never replays the previous account or its profile`() = runTest {
        val firstId = AccountIdFactory.create()
        val nextId = AccountIdFactory.create()
        val first = LegacyAccount(
            id = firstId, name = "First", email = "first@example.invalid", profile = mock(),
            incomingServerSettings = mock(), outgoingServerSettings = mock(), identities = emptyList(),
        )
        val next = first.copy(id = nextId, name = "Next", email = "next@example.invalid", profile = mock())
        val recreated = next.copy(name = "Recreated", profile = mock())
        val firstSource = MutableStateFlow<LegacyAccount?>(first)
        val nextSource = MutableSharedFlow<LegacyAccount?>(replay = 1)
        val manager = mock<LegacyAccountManager>()
        whenever(manager.observeAll()).thenReturn(flowOf(listOf(first, next)))
        whenever(manager.observeById(firstId)).thenReturn(firstSource)
        whenever(manager.observeById(nextId)).thenReturn(nextSource)
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val model = AccountSettingsViewModel(manager, mock(), SpecialFolderSelectionStrategy(), dispatcher)
        try {
            val oldRoute = model.getAccount(firstId)
            assertThat(oldRoute.value).isEqualTo(first)
            val current = model.getAccount(nextId)
            assertThat(current.value).isNull()
            firstSource.value = first.copy(name = "Old route changed")
            runCurrent()
            assertThat(current.value).isNull()

            nextSource.emit(next)
            runCurrent()
            assertThat(current.value?.profile).isEqualTo(next.profile)
            nextSource.emit(null)
            runCurrent()
            assertThat(current.value).isNull()
            nextSource.emit(recreated)
            runCurrent()
            assertThat(model.getAccountBlocking(nextId)).isEqualTo(recreated)
            assertThat(oldRoute.value).isEqualTo(first)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
