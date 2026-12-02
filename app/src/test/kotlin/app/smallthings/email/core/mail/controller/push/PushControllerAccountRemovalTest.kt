package app.smallthings.email.legacy.controller.push

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.requireAccount
import app.smallthings.email.core.android.network.ConnectivityManager
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.notification.FakePlatformConfigProvider
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class PushControllerAccountRemovalTest : LegacyMailRobolectricTest() {
    @Test
    fun removalWhileFactoryIsResolvingAccountDoesNotStopObserver() = testRemoval(removeInFactory = true)

    @Test
    fun removalAfterCapabilityCheckDoesNotStartRemovedAccountPusher() = testRemoval(removeInFactory = false)

    @Test
    fun invalidBackendConfigurationIsNotTreatedAsRemoval() {
        val registered = finishedAccount()
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findById(registered.id)).thenReturn(registered)
        val failure = IllegalStateException("Invalid backend configuration")
        val factory = object : BackendFactory {
            override fun createBackend(accountId: AccountId): Backend = throw failure
        }
        val manager = BackendManager(mapOf(registered.incomingServerSettings.type to factory), accounts)

        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            manager.getActiveBackendOrNull(registered.id)
        })
    }

    private fun testRemoval(removeInFactory: Boolean) = runBlocking {
        RuntimeEnvironment.getApplication()
        val removed = finishedAccount()
        val survivor = finishedAccount()
        val snapshots = MutableStateFlow<List<LegacyAccount>>(emptyList())
        val registry = mutableMapOf(removed.id to removed, survivor.id to survivor)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.observeAll()).thenReturn(snapshots)
        whenever(accounts.findAll()).thenAnswer { snapshots.value }
        whenever(accounts.findById(any())).thenAnswer { registry[it.getArgument(0)] }
        val removedBackend = mock<Backend>()
        whenever(removedBackend.isPushCapable).thenReturn(true)
        val survivorBackend = mock<Backend>()
        val survivorPusher = mock<BackendPusher>()
        whenever(survivorBackend.isPushCapable).thenReturn(true)
        whenever(survivorBackend.createPusher(any())).thenReturn(survivorPusher)
        val factory = object : BackendFactory {
            override fun createBackend(accountId: AccountId): Backend {
                if (removeInFactory && accountId == removed.id) registry.remove(accountId)
                // The production backend factories repeat the registry lookup during construction.
                accounts.requireAccount(accountId)
                return if (accountId == removed.id) removedBackend else survivorBackend
            }
        }
        val backendManager = BackendManager(mapOf(removed.incomingServerSettings.type to factory), accounts)
        backendManager.getBackend(survivor.id)
        val tracking = mock<PushFolderTrackingRepository>()
        whenever(tracking.observeEnabled(any())).thenReturn(emptyFlow())
        whenever(tracking.isEnabled(removed.id)).thenAnswer {
            registry.remove(removed.id)
            Outcome.Success(true)
        }
        whenever(tracking.isEnabled(survivor.id)).thenReturn(Outcome.Success(true))
        val query = mock<PushFoldersQueryRepository>()
        whenever(query.observeAllByAccountId(any())).thenReturn(emptyFlow())
        val pusherFactory = mock<AccountPushControllerFactory>()
        whenever(pusherFactory.create(any())).thenAnswer {
            AccountPushController(backendManager, query, mock(), it.getArgument(0), mock(), Dispatchers.Unconfined)
        }
        val settingsManager = mock<GeneralSettingsManager>()
        whenever(settingsManager.getSettings()).thenReturn(GeneralSettings(FakePlatformConfigProvider()))
        whenever(settingsManager.getConfigFlow()).thenReturn(emptyFlow())
        val alarms = mock<AlarmPermissionManager>()
        whenever(alarms.canScheduleExactAlarms()).thenReturn(true)
        val connectivity = mock<ConnectivityManager>()
        whenever(connectivity.isNetworkAvailable()).thenReturn(true)
        val errors = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> errors.add(error) },
        )
        val controller = PushController(
            accounts, settingsManager, backendManager, mock(), mock(), mock(), alarms, mock(), connectivity,
            pusherFactory, tracking, scope, Dispatchers.Unconfined,
        )
        try {
            controller.init()
            snapshots.value = listOf(removed)
            assertEquals(emptyList<Throwable>(), errors)
            verify(removedBackend, never()).createPusher(any())

            snapshots.value = listOf(survivor)
            verify(survivorPusher).start()
            assertEquals(emptyList<Throwable>(), errors)

            snapshots.value = emptyList()
            verify(survivorPusher).stop()
        } finally {
            scope.cancel()
        }
    }

    private fun finishedAccount() =
        FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(isFinishedSetup = true)
}
