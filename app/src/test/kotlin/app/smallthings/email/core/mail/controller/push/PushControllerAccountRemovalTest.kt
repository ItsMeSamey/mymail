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
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendPusher
import app.smallthings.email.legacy.notification.FakePlatformConfigProvider
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertTrue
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

class PushControllerInitializationTest : LegacyMailRobolectricTest() {
    @Test
    fun suspendedSnapshotCannotStartAnAccountRemovedByANewerUpdate() = runBlocking {
        RuntimeEnvironment.getApplication()
        val account = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(isFinishedSetup = true)
        val snapshots = MutableStateFlow(listOf(account))
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.observeAll()).thenReturn(snapshots)
        whenever(accounts.findAll()).thenAnswer { snapshots.value }
        val backend = mock<Backend>()
        whenever(backend.isPushCapable).thenReturn(true)
        val backends = mock<BackendManager>()
        whenever(backends.getActiveBackendOrNull(account.id)).thenReturn(backend)
        val settings = mock<GeneralSettingsManager>()
        whenever(settings.getSettings()).thenReturn(GeneralSettings(FakePlatformConfigProvider()))
        whenever(settings.getConfigFlow()).thenReturn(emptyFlow())
        val alarms = mock<AlarmPermissionManager>()
        whenever(alarms.canScheduleExactAlarms()).thenReturn(true)
        val network = mock<ConnectivityManager>()
        whenever(network.isNetworkAvailable()).thenReturn(true)
        val pending = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val tracking = object : PushFolderTrackingRepository {
            override fun observeEnabled(accountId: AccountId) = emptyFlow<Outcome<Boolean, FolderError>>()
            override suspend fun isEnabled(accountId: AccountId): Outcome<Boolean, FolderError> {
                entered.complete(Unit)
                pending.await()
                return Outcome.Success(true)
            }
            override suspend fun disable(accountId: AccountId): Outcome<Unit, FolderError> = Outcome.Success(Unit)
        }
        val factory = mock<AccountPushControllerFactory>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = PushController(accounts, settings, backends, mock(), mock(), mock(), alarms, mock(),
                network, factory, tracking, scope, Dispatchers.Unconfined)
            controller.init()
            assertTrue(entered.isCompleted)
            snapshots.value = emptyList()
            pending.complete(Unit)
            verify(factory, never()).create(account.id)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun repeatedInitReturnsWhileFirstInitIsStartingAnAccountPusher() = runBlocking {
        RuntimeEnvironment.getApplication()
        val account = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(isFinishedSetup = true)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.observeAll()).thenReturn(emptyFlow())
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val backend = mock<Backend>()
        whenever(backend.isPushCapable).thenReturn(true)
        val backendManager = mock<BackendManager>()
        whenever(backendManager.getActiveBackendOrNull(account.id)).thenReturn(backend)
        val settings = mock<GeneralSettingsManager>()
        whenever(settings.getSettings()).thenReturn(GeneralSettings(FakePlatformConfigProvider()))
        whenever(settings.getConfigFlow()).thenReturn(emptyFlow())
        val alarms = mock<AlarmPermissionManager>()
        whenever(alarms.canScheduleExactAlarms()).thenReturn(true)
        val connectivity = mock<ConnectivityManager>()
        whenever(connectivity.isNetworkAvailable()).thenReturn(true)
        val tracking = mock<PushFolderTrackingRepository>()
        whenever(tracking.isEnabled(account.id)).thenReturn(Outcome.Success(true))
        whenever(tracking.observeEnabled(account.id)).thenReturn(emptyFlow())

        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val pusher = mock<AccountPushController>()
        whenever(pusher.start()).thenAnswer {
            startEntered.countDown()
            releaseStart.await()
            true
        }
        val pusherFactory = mock<AccountPushControllerFactory>()
        whenever(pusherFactory.create(account.id)).thenReturn(pusher)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, failure -> failures.add(failure) },
        )
        val controller = PushController(
            accounts, settings, backendManager, mock(), mock(), mock(), alarms, mock(), connectivity,
            pusherFactory, tracking, scope, Dispatchers.Unconfined,
        )
        val callers = Executors.newFixedThreadPool(2)
        try {
            val first = callers.submit { controller.init() }
            assertTrue("First init never reached backend push startup", startEntered.await(10, SECONDS))

            // The sole reconciliation consumer is blocked in start(), not an Activity caller.
            val repeated = callers.submit { controller.init() }
            repeated.get(10, SECONDS)
            releaseStart.countDown()
            first.get(10, SECONDS)

            assertTrue("Push initialization failed: $failures", failures.isEmpty())
            verify(pusher).start()
            verify(accounts).observeAll()
            verify(settings).getConfigFlow()
            verify(backendManager).addListener(any())
        } finally {
            releaseStart.countDown()
            callers.shutdownNow()
            scope.cancel()
        }
    }
}
