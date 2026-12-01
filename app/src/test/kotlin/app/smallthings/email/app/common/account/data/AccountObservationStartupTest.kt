package app.smallthings.email.app.common.account.data

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountIdFactory
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class AccountObservationStartupTest {
    @Test
    fun `cold observation queues storage while warm observers immediately see live membership`() = runTest {
        val id = AccountIdFactory.create()
        val active = LegacyAccount(
            id = id, name = "First", email = "first@example.invalid", profile = mock(),
            incomingServerSettings = mock(), outgoingServerSettings = mock(), identities = emptyList(),
            isFinishedSetup = true,
        )
        val unfinished = active.copy(id = AccountIdFactory.create(), isFinishedSetup = false)
        val replacement = active.copy(name = "Recreated", email = "new@example.invalid")
        val storage = mock<AccountLocalDataSource>()
        whenever(storage.loadAll()).thenReturn(listOf(active, unfinished))
        whenever(storage.getById(id)).thenReturn(replacement)
        val manager = DefaultLegacyAccountManager(
            storage, LegacyInMemoryAccountCache(), mock(), mock(), StandardTestDispatcher(testScheduler),
        )

        val cold = mutableListOf<List<LegacyAccount>>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeAll().toList(cold) }
        verify(storage, never()).loadAll()
        assertThat(cold).isEmpty()
        runCurrent()
        assertThat(cold).containsExactly(listOf(active))

        val warm = mutableListOf<List<LegacyAccount>>()
        val selected = mutableListOf<LegacyAccount?>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeAll().toList(warm) }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { manager.observeById(id).toList(selected) }
        assertThat(warm).containsExactly(listOf(active))
        assertThat(selected).containsExactly(active)

        manager.delete(id)
        runCurrent()
        manager.createSync(replacement)
        runCurrent()
        assertThat(warm).containsExactly(listOf(active), emptyList<LegacyAccount>(), listOf(replacement))
        assertThat(selected).containsExactly(active, null, replacement)
        verify(storage).loadAll()
    }
}
