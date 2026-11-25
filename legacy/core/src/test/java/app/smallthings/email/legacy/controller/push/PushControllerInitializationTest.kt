package app.smallthings.email.legacy.controller.push

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.network.ConnectivityManager
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.notification.FakePlatformConfigProvider
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class PushControllerInitializationTest : LegacyMailRobolectricTest() {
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

            // updatePushers holds its state lock until start() returns. A second Activity can open now.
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
