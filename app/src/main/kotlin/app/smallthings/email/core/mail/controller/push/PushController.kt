package app.smallthings.email.legacy.controller.push

import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.notification.PushNotificationManager
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.backend.BackendChangedListener
import app.smallthings.email.legacy.notification.PushNotificationState.ALARM_PERMISSION_MISSING
import app.smallthings.email.legacy.notification.PushNotificationState.LISTENING
import app.smallthings.email.legacy.notification.PushNotificationState.WAIT_BACKGROUND_SYNC
import app.smallthings.email.legacy.notification.PushNotificationState.WAIT_NETWORK
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.network.ConnectivityChangeListener
import app.smallthings.email.core.android.network.ConnectivityManager
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.BackgroundOps
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.legacy.logging.Log

private const val TAG = "PushController"

/**
 * Starts and stops [AccountPushController]s as necessary. Manages the Push foreground service.
 */
@Suppress("LongParameterList")
class PushController internal constructor(
    private val accountManager: LegacyAccountManager,
    private val generalSettingsManager: GeneralSettingsManager,
    private val backendManager: BackendManager,
    private val pushServiceManager: PushServiceManager,
    private val bootCompleteManager: BootCompleteManager,
    private val autoSyncManager: AutoSyncManager,
    private val alarmPermissionManager: AlarmPermissionManager,
    private val pushNotificationManager: PushNotificationManager,
    private val connectivityManager: ConnectivityManager,
    private val accountPushControllerFactory: AccountPushControllerFactory,
    private val pushFolderTrackingRepository: PushFolderTrackingRepository,
    private val coroutineScope: CoroutineScope = GlobalScope,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val initializationStarted = AtomicBoolean()
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private var revision = 0L
    private var networkChanged = false
    private val invalidated = mutableSetOf<AccountId>()

    // Only the single consumer touches these resources. No dispatcher thread
    // is reserved when idle, and no backend runs inside the event lock.
    private val pushers = mutableMapOf<AccountId, AccountPushController>()
    private val collectors = mutableMapOf<AccountId, Job>()
    private val backendListener = BackendChangedListener { signal(backend = it) }
    private val autoSyncListener = AutoSyncListener { signal() }
    private val alarmPermissionListener = AlarmPermissionListener { signal() }
    private val connectivityListener = object : ConnectivityChangeListener {
        override fun onConnectivityChanged() = signal(reconnect = true)
        override fun onConnectivityLost() = signal()
    }

    private fun signal(backend: AccountId? = null, reconnect: Boolean = false) {
        synchronized(lock) {
            revision++
            if (backend != null) invalidated.add(backend)
            networkChanged = networkChanged || reconnect
        }
        updates.trySend(Unit)
    }

    /** Only call when foreground service startup is allowed. Never block Activity startup on a pusher. */
    fun init() {
        if (!initializationStarted.compareAndSet(false, true)) return
        coroutineScope.launch(coroutineDispatcher) {
            supervisorScope {
                launch { accountManager.observeAll().distinctUntilChanged().collect { signal() } }
                launch {
                    generalSettingsManager.getConfigFlow().map { it.network.backgroundOps }
                        .distinctUntilChanged().collect { signal() }
                }
                backendManager.addListener(backendListener)
                try {
                    signal()
                    for (event in updates) {
                        try {
                            reconcile(this)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Log.e(TAG, failure, "Could not reconcile push subscriptions")
                        }
                    }
                } finally {
                    backendManager.removeListener(backendListener)
                    collectors.values.forEach { it.cancel() }
                    pushers.values.forEach { it.stop() }
                    stopServices()
                }
            }
        }
    }

    fun disablePush() {
        coroutineScope.launch(coroutineDispatcher) {
            try {
                for (account in accountManager.findAll()) pushFolderTrackingRepository.disable(account.id)
            } finally {
                signal()
            }
        }
    }

    // mail_backend::imap::push. Keep account IDs, service handles and listeners on the host.
    private enum class Action { Keep, Start, Stop, Replace, Reconnect }
    private enum class Service { Stop, WaitSync, WaitNetwork, WaitAlarm, Listen }

    private suspend fun reconcile(scope: CoroutineScope) {
        val snapshot = synchronized(lock) { revision }
        val allowed = generalSettingsManager.getSettings().network.backgroundOps != BackgroundOps.NEVER
        val capable = linkedSetOf<AccountId>()
        val enabled = mutableSetOf<AccountId>()
        if (allowed) {
            for (account in accountManager.findAll()) {
                val id = account.id
                if (backendManager.getActiveBackendOrNull(id)?.isPushCapable != true) continue
                capable.add(id)
                val result = pushFolderTrackingRepository.isEnabled(id)
                if (result.fold(onSuccess = { it }, onFailure = { false })) enabled.add(id)
            }
        }
        val ids = enabled + pushers.keys
        val actions = ByteArray(ids.size)
        val alarm = enabled.isNotEmpty() && alarmPermissionManager.canScheduleExactAlarms()
        val system = enabled.isNotEmpty() && !autoSyncManager.isAutoSyncDisabled
        val online = enabled.isNotEmpty() && connectivityManager.isNetworkAvailable()
        scope.ensureActive()
        val reconnect = synchronized(lock) {
            // A settings/backend event during a suspended lookup has already
            // queued another pass. Leave its invalidations and reconnect intact.
            if (revision != snapshot) return
            for ((index, id) in ids.withIndex()) {
                actions[index] = ((if (id in enabled) 1 else 0) + (if (id in pushers) 2 else 0) +
                    (if (id in invalidated) 4 else 0)).toByte()
            }
            networkChanged
        }
        val mode = Service.entries[MailBackend.push(actions, allowed, system, online, alarm, reconnect)]
        for ((index, id) in ids.withIndex()) {
            when (Action.entries[actions[index].toInt()]) {
                Action.Stop, Action.Replace -> {
                    pushers[id]?.stop()
                    pushers.remove(id)
                }
                else -> Unit
            }
        }
        for ((index, id) in ids.withIndex()) {
            when (Action.entries[actions[index].toInt()]) {
                Action.Start, Action.Replace -> {
                    val pusher = accountPushControllerFactory.create(id)
                    if (pusher.start()) pushers[id] = pusher
                }
                Action.Reconnect -> pushers[id]?.reconnect()
                else -> Unit
            }
        }

        synchronized(lock) {
            if (revision == snapshot) {
                invalidated.clear()
                networkChanged = false
            }
        }
        val iterator = collectors.iterator()
        while (iterator.hasNext()) {
            val (id, job) = iterator.next()
            if (id !in capable) {
                iterator.remove()
                job.cancel()
            }
        }
        for (id in capable) {
            collectors.getOrPut(id) {
                scope.launch { pushFolderTrackingRepository.observeEnabled(id).collect { signal() } }
            }
        }
        val state = when (mode) {
            Service.Stop -> null
            Service.WaitSync -> WAIT_BACKGROUND_SYNC
            Service.WaitNetwork -> WAIT_NETWORK
            Service.WaitAlarm -> ALARM_PERMISSION_MISSING
            Service.Listen -> if (pushers.isEmpty()) null else LISTENING
        }
        if (state == null) return stopServices()
        if (pushNotificationManager.notificationState != state) pushNotificationManager.notificationState = state
        pushServiceManager.start()
        bootCompleteManager.enableReceiver()
        if (autoSyncManager.respectSystemAutoSync) autoSyncManager.registerListener(autoSyncListener)
        else autoSyncManager.unregisterListener()
        if (alarm) alarmPermissionManager.unregisterListener()
        else alarmPermissionManager.registerListener(alarmPermissionListener)
        connectivityManager.addListener(connectivityListener)
        connectivityManager.start()
    }

    private fun stopServices() {
        pushServiceManager.stop()
        bootCompleteManager.disableReceiver()
        autoSyncManager.unregisterListener()
        alarmPermissionManager.unregisterListener()
        connectivityManager.removeListener(connectivityListener)
        connectivityManager.stop()
    }
}
