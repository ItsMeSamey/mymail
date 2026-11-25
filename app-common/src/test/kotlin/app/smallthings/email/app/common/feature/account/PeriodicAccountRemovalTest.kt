package app.smallthings.email.app.common.feature.account

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.workDataOf
import app.smallthings.email.app.common.startup.DefaultStartupRouter
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.BackgroundOps
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.legacy.AppConfig
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.DefaultAppConfig
import app.smallthings.email.legacy.LocalKeyStoreManager
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.job.MailSyncWorker
import app.smallthings.email.legacy.job.MailSyncWorkerManager
import app.smallthings.email.legacy.job.jobModule
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.preferences.UnifiedInboxConfigurator
import app.smallthings.email.legacy.notification.NotificationController
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = PeriodicAccountRemovalTest.WorkApplication::class)
@OptIn(ExperimentalTime::class)
class PeriodicAccountRemovalTest {
    class WorkApplication : Application(), Configuration.Provider {
        override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()
    }

    private val account = syntheticAccount()
    private val accounts = FakeLegacyAccountManager(listOf(account))
    private val startupJob = SupervisorJob()
    private val notifications = mock<NotificationController>()
    private val controller = mock<MessagingController>()
    private val settings = mock<GeneralSettingsManager>()
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val workManager: WorkManager get() = WorkManager.getInstance(context)
    private var deleteFailure: IllegalStateException? = null
    private var afterRepositoryDelete: () -> Unit = {}
    private lateinit var koin: Koin

    @Before
    fun setUp() {
        val testContext = context
        val logger = mock<Logger>()
        Log.logger = logger
        setBackgroundOps(BackgroundOps.ALWAYS)
        whenever(controller.performPeriodicMailSync(account.id)).thenReturn(true)
        val store = mock<LocalStore>()
        val stores = mock<LocalStoreProvider> { on { getInstance(account.id) } doReturn store }
        val accountRepository = object : AccountRepository {
            override fun delete(accountId: AccountId) {
                deleteFailure?.let { throw it }
                accounts.remove(accountId)
                afterRepositoryDelete()
            }
        }
        koin = startKoin {
            modules(jobModule, appCommonFeatureAccountModule, module {
                single<Context> { testContext }
                single<CoroutineScope>(named("AppCoroutineScope")) { CoroutineScope(startupJob) }
                single<NotificationController> { notifications }
                single<LegacyAccountManager> { accounts }
                single<AccountRepository> { accountRepository }
                single<GeneralSettingsManager> { settings }
                single<Clock> { Clock.System }
                single<Logger> { logger }
                single<Logger>(named("syncDebug")) { logger }
                single<AppConfig> { DefaultAppConfig(emptyList()) }
                single<LocalStoreProvider> { stores }
                single<MessagingController> { controller }
                single<BackendManager> { mock() }
                single<LocalKeyStoreManager> { mock() }
                single<UnifiedInboxConfigurator> { mock() }
                single<AvatarImageRepository> { mock() }
                single<MessageStoreManager> { mock() }
            })
        }.koin
    }

    @After
    fun tearDown() {
        startupJob.cancel()
        stopKoin()
    }

    @Test
    fun emptyCoreStartupDoesNotResolvePollingServices() = runBlocking {
        accounts.remove(account.id)
        // AndroidX startup is independent of Core. Fail only if this app startup path resolves polling.
        koin.loadModules(listOf(module {
            single<LegacyMailJobManager> { error("Empty startup resolved mail jobs") }
            single<MailSyncWorkerManager> { error("Empty startup resolved the poll scheduler") }
            single<WorkManager> { error("Empty startup resolved WorkManager") }
        }))
        Core.init(context)
        startupJob.complete()
        startupJob.join()
        verify(notifications).restoreNewMailNotifications(emptyList())
    }

    @Test
    fun workerSkipsAccountMarkedForRemoval() {
        accounts.updateSync(account.id) { it.copy(isFinishedSetup = false) }
        assertEquals(Result.success(), runWorker())
        verifyNoInteractions(controller)
    }

    @Test
    fun workerSyncsFinishedEligibleAccount() {
        assertEquals(Result.success(), runWorker())
        verify(controller).performPeriodicMailSync(account.id)
    }

    @Test
    fun lastAccountRemovalRetiresOnlyItsPeriodicRequest() {
        val owned = seed(account.id)
        val unrelated = seed(AccountIdFactory.create())
        // The explicit, synchronous entry point is also used by owned fixture cleanup.
        koin.get<AccountRemover>().removeAccount(account.id)
        assertNull(accounts.findById(account.id))
        verify(controller).deleteAccount(account.id)
        assertEquals(WorkInfo.State.CANCELLED, state(owned))
        assertEquals(WorkInfo.State.ENQUEUED, state(unrelated))
    }

    @Test
    fun removalReentryAfterRepositoryDeletionRetiresOutstandingRequest() {
        val owned = seed(account.id)
        accounts.remove(account.id)
        assertEquals(Result.success(), runRemoval(workDataOf("accountUuid" to account.id.toString())))
        assertEquals(WorkInfo.State.CANCELLED, state(owned))
        verifyNoInteractions(controller)
    }

    @Test
    fun failedRepositoryDeletionLeavesMarkedAccountAndItsRecoveryIntact() {
        val owned = seed(account.id)
        val input = admitRemoval()
        deleteFailure = IllegalStateException("Synthetic repository failure")
        assertThrows(IllegalStateException::class.java) {
            runRemoval(input)
        }
        assertFalse(requireNotNull(accounts.findById(account.id)).isFinishedSetup)
        assertEquals(WorkInfo.State.ENQUEUED, state(owned))
        deleteFailure = null
        assertEquals(Result.success(), runRemoval(input, attempt = 1))
        assertNull(accounts.findById(account.id))
        assertEquals(WorkInfo.State.CANCELLED, state(owned))
    }

    @Test
    fun removalWorkerRetriesFailedCancellationAfterDataWasDeleted() {
        val owned = seed(account.id)
        val input = admitRemoval()
        failNextCancellation()
        assertEquals(Result.retry(), runRemoval(input))
        assertNull(accounts.findById(account.id))
        assertEquals(WorkInfo.State.ENQUEUED, state(owned))
        assertEquals(Result.success(), runRemoval(input, attempt = 1))
        assertEquals(WorkInfo.State.CANCELLED, state(owned))
        verify(controller).deleteAccount(account.id)
    }

    @Test
    fun retryAfterCancellationFailurePreservesReimportedAccountAndItsAccess() {
        var hasGrant = true
        var retirements = 0
        koin.declare<AccountRemovalGate>(AccountRemovalGate { _, remove ->
            retirements++
            hasGrant = false
            remove()
        })
        seed(account.id)
        val input = admitRemoval()
        failNextCancellation()
        assertEquals(Result.retry(), runRemoval(input))
        assertNull(accounts.findById(account.id))
        assertFalse(hasGrant)

        val successor = account.copy(name = "Reimported")
        accounts.createSync(successor)
        hasGrant = true
        val replacement = seed(successor.id)
        assertEquals(Result.success(), runRemoval(input, attempt = 1))
        assertEquals(successor, accounts.findById(account.id))
        assertTrue(hasGrant)
        assertEquals(1, retirements)
        verify(controller).deleteAccount(account.id)
        verify(koin.get<LocalStoreProvider>()).removeInstance(account.id)
        verify(koin.get<MessageStoreManager>()).removeMessageStore(account.id)
        assertEquals(WorkInfo.State.ENQUEUED, state(replacement))
    }

    @Test
    fun duplicateWorkerCannotConsumeSuccessorsAuthorizedRemoval() {
        var retirements = 0
        koin.declare<AccountRemovalGate>(AccountRemovalGate { _, remove ->
            retirements++
            remove()
        })
        val first = admitRemoval()
        val duplicate = admitRemoval()
        assertEquals(Result.success(), runRemoval(first))
        assertNull(accounts.findById(account.id))

        accounts.createSync(account.copy(name = "Reimported"))
        val successor = admitRemoval()
        val markedSuccessor = requireNotNull(accounts.findById(account.id))
        assertFalse(markedSuccessor.isFinishedSetup)
        assertEquals(Result.success(), runRemoval(duplicate))
        assertEquals(markedSuccessor, accounts.findById(account.id))
        assertEquals(1, retirements)
        assertEquals(Result.success(), runRemoval(successor))
        assertNull(accounts.findById(account.id))
        assertEquals(2, retirements)
        verify(controller, times(2)).deleteAccount(account.id)
    }

    @Test
    fun removalFinishesUuidScopedCleanupBeforeImportCanReuseUuid() {
        val successor = account.copy(name = "Reimported")
        val input = admitRemoval()
        val original = requireNotNull(accounts.findById(account.id))
        var replacement: UUID? = null
        afterRepositoryDelete = {
            runBlocking { verify(koin.get<AvatarImageRepository>()).delete(account.id) }
            verify(koin.get<LocalKeyStoreManager>()).deleteCertificates(original)
            accounts.createSync(successor)
            replacement = seed(account.id)
        }
        assertEquals(Result.success(), runRemoval(input))
        assertEquals(successor, accounts.findById(account.id))
        seed(AccountIdFactory.create())
        assertEquals(WorkInfo.State.ENQUEUED, state(requireNotNull(replacement)))
    }

    private fun failNextCancellation() {
        val realWorkManager = workManager
        val failedFuture = mock<ListenableFuture<Operation.State.SUCCESS>>()
        whenever(failedFuture.get()).thenThrow(ExecutionException(IllegalStateException("Synthetic cancellation failure")))
        val failed = mock<Operation> { on { result } doReturn failedFuture }
        var failOnce = true
        val manager = mock<WorkManager>()
        whenever(manager.cancelUniqueWork(name(account.id))).thenAnswer {
            if (failOnce) {
                failOnce = false
                failed
            } else {
                realWorkManager.cancelUniqueWork(name(account.id))
            }
        }
        koin.declare<WorkManager>(manager)
    }

    @Test
    fun legacyUuidOnlyWorkerReticketsAnUnfinishedAccountWithoutRetiringIt() {
        var retirements = 0
        koin.declare<AccountRemovalGate>(AccountRemovalGate { _, remove ->
            retirements++
            remove()
        })
        accounts.updateSync(account.id) { it.copy(isFinishedSetup = false) }
        val legacyInput = workDataOf("accountUuid" to account.id.toString())
        koin.get<MailSyncWorkerManager>()
        val recovered = captureRemoval {
            assertEquals(Result.success(), runRemoval(legacyInput))
            assertFalse(requireNotNull(accounts.findById(account.id)).isFinishedSetup)
            assertEquals(0, retirements)
        }
        assertEquals(Result.success(), runRemoval(legacyInput, attempt = 1))
        assertEquals(0, retirements)
        verifyNoInteractions(controller)
        assertEquals(Result.success(), runRemoval(recovered))
        assertNull(accounts.findById(account.id))
        assertEquals(1, retirements)
    }

    @Test
    fun startupRecoveryOfStaleSnapshotCannotMarkFinishedSuccessor() {
        val stale = account.copy(isFinishedSetup = false)
        val startupAccounts = mock<LegacyAccountManager> { on { findAll() } doReturn listOf(stale) }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val router = DefaultStartupRouter(startupAccounts, DefaultBackgroundAccountRemover(context, accounts))
        val input = captureRemoval { router.routeToNextScreen(activity) }
        assertEquals(account, accounts.findById(account.id))
        assertEquals(Result.success(), runRemoval(input))
        assertEquals(account, accounts.findById(account.id))
        verifyNoInteractions(controller)
    }

    @Test
    fun currentFinishedAccountGetsItsNamedPeriodicRequest() = runBlocking {
        koin.get<MailSyncWorkerManager>().reconcileMailSync(account)
        val entry = workManager.getWorkInfosForUniqueWork(name(account.id)).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, entry.state)
        assertTrue(MailSyncWorkerManager.MAIL_SYNC_TAG in entry.tags)
    }

    @Test
    fun schedulingOldFinishedSnapshotAfterRemovalMarkerCannotRearmPoll() = runBlocking {
        val previous = seed(account.id)
        accounts.updateSync(account.id) { it.copy(isFinishedSetup = false) }
        koin.get<MailSyncWorkerManager>().reconcileMailSync(account)
        assertEquals(WorkInfo.State.CANCELLED, state(previous))
        assertFalse(workManager.getWorkInfosForUniqueWork(name(account.id)).get().any { !it.state.isFinished })
    }

    @Test
    fun bulkSchedulingOldSnapshotAfterDeletionCannotRearmPoll() {
        accounts.remove(account.id)
        koin.get<MailSyncWorkerManager>().scheduleMailSync(account)
        // The completed unrelated enqueue fences earlier WorkManager submissions on its serial task executor.
        seed(AccountIdFactory.create())
        assertFalse(workManager.getWorkInfosForUniqueWork(name(account.id)).get().any { !it.state.isFinished })
    }

    @Test
    fun orphanWorkerRetiresItsOwnRequestEvenWhenBackgroundPollingIsOff() {
        val owned = seed(account.id)
        val unrelated = seed(AccountIdFactory.create())
        accounts.remove(account.id)
        setBackgroundOps(BackgroundOps.NEVER)
        runWorker(owned)
        seed(AccountIdFactory.create())
        assertEquals(WorkInfo.State.CANCELLED, state(owned))
        assertEquals(WorkInfo.State.ENQUEUED, state(unrelated))
        verifyNoInteractions(controller)
    }

    @Test
    fun staleOrphanWorkerCannotCancelReplacementWithSameUniqueName() {
        val old = seed(account.id)
        val replacement = seed(account.id)
        accounts.remove(account.id)
        runWorker(old)
        seed(AccountIdFactory.create())
        assertEquals(WorkInfo.State.ENQUEUED, state(replacement))
        verifyNoInteractions(controller)
    }

    private fun name(id: AccountId) = "MailSync:$id"

    private fun admitRemoval(): Data = captureRemoval {
        DefaultBackgroundAccountRemover(context, accounts).removeAccountAsync(account.id)
    }

    private fun captureRemoval(enqueue: () -> Unit): Data {
        // Capture the real producer's durable input without letting Android schedule the destructive worker.
        val manager = mock<WorkManagerImpl>()
        val previous = WorkManagerImpl.getInstance(context)
        WorkManagerImpl.setDelegate(manager)
        try {
            enqueue()
        } finally {
            WorkManagerImpl.setDelegate(previous)
        }
        val request = argumentCaptor<WorkRequest>()
        verify(manager).enqueue(request.capture())
        return request.firstValue.workSpec.input
    }

    private fun runRemoval(data: Data, attempt: Int = 0): Result {
        val params = mock<WorkerParameters> {
            on { inputData } doReturn data
            on { runAttemptCount } doReturn attempt
        }
        return AccountRemoverWorker(koin.get(), mock(), context, params).doWork()
    }

    private fun seed(id: AccountId): UUID {
        val request = PeriodicWorkRequestBuilder<MailSyncWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(1, TimeUnit.DAYS)
            .setInputData(workDataOf(MailSyncWorker.EXTRA_ACCOUNT_UUID to id.toString()))
            .addTag(MailSyncWorkerManager.MAIL_SYNC_TAG)
            .build()
        workManager.enqueueUniquePeriodicWork(name(id), ExistingPeriodicWorkPolicy.REPLACE, request)
            .result.get()
        assertEquals(WorkInfo.State.ENQUEUED, state(request.id))
        return request.id
    }

    private fun state(id: UUID) = workManager.getWorkInfoById(id).get()?.state

    private fun runWorker(workId: UUID = UUID.randomUUID()): Result {
        val data = workDataOf(MailSyncWorker.EXTRA_ACCOUNT_UUID to account.id.toString())
        val parameters = mock<WorkerParameters> {
            on { inputData } doReturn data
            on { id } doReturn workId
        }
        return MailSyncWorker(controller, accounts, settings, context, parameters).doWork()
    }

    private fun setBackgroundOps(ops: BackgroundOps) {
        val config = GeneralSettings(platformConfigProvider = mock())
        whenever(settings.getConfig()).thenReturn(config.copy(network = config.network.copy(backgroundOps = ops)))
    }

    private fun syntheticAccount(): LegacyAccount {
        val server = ServerSettings(
            "imap", "fixture.invalid", 993, ConnectionSecurity.SSL_TLS_REQUIRED, AuthType.PLAIN,
            "fixture", "synthetic-only", null,
        )
        return LegacyAccount(
            id = AccountIdFactory.create(), name = "Synthetic", email = "poll@example.invalid", profile = mock(),
            incomingServerSettings = server, outgoingServerSettings = server, identities = emptyList(),
            isFinishedSetup = true, automaticCheckIntervalMinutes = 1440, lastSyncTime = System.currentTimeMillis(),
        )
    }
}
