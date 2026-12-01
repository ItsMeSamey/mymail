package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Wakes the existing application scope after a successful remote MIME write. Never schedules a periodic scan. */
internal object StorageQuotaMaintenance {
    private val writes = MutableStateFlow(0L)
    private val completedChanges = MutableStateFlow(0L)
    val revisions = completedChanges.asStateFlow()
    private val readers = AtomicInteger()
    private val admission = Mutex()
    @Volatile var hasRemovedMailParts = false
        private set

    /** A manual removal invalidates any automatic plan measured before this commit. */
    suspend fun removeWhileIdle(remove: suspend () -> Boolean): Boolean =
        removeIfIdle { remove().also { if (it) downloaded() } }

    private suspend fun removeIfIdle(remove: suspend () -> Boolean): Boolean = admission.withLock {
        if (readers.get() != 0) return@withLock false
        remove().also { if (it) hasRemovedMailParts = true }
    }
    @Volatile private var interactiveDownload = TimeSource.Monotonic.markNow() - 1.minutes

    /** Give an explicit complete download time to be opened or retrieved by its requesting client. */
    fun interactiveDownloadCompleted() {
        interactiveDownload = TimeSource.Monotonic.markNow()
        downloaded()
    }

    /** Keep a native view/export's source available through creation of its own file or open descriptor. */
    suspend fun whileOpeningAttachment(action: suspend () -> Unit) {
        admission.withLock { readers.incrementAndGet() }
        downloaded()
        try {
            action()
        } finally {
            readers.decrementAndGet()
            downloaded()
        }
    }

    fun downloaded() = writes.update { it + 1 }

    fun start(
        scope: CoroutineScope,
        settings: () -> NetworkSettingsPreferenceManager,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        store: () -> MailPartQuotaStore,
    ) = scope.launch(dispatcher) {
        val preferences = settings()
        preferences.getConfigFlow().map { config ->
            val limits = config.storageLimits
            limits.value(StorageLimitKey.ATTACHMENTS) to limits.value(StorageLimitKey.OFFLINE_MESSAGES)
        }.distinctUntilChanged().collectLatest { (attachments, offline) ->
            if (attachments == 0 && offline == 0) return@collectLatest
            // StateFlow conflates bursts while a pass is running. Its initial value covers process restart.
            writes.collect { revision ->
                val graceMillis = (1.minutes - interactiveDownload.elapsedNow()).inWholeMilliseconds
                delay(maxOf(500L, graceMillis))
                if (readers.get() != 0 || writes.value != revision) return@collect
                for ((category, key, mib) in listOf(
                    Triple(StorageCategory.ATTACHMENTS, StorageLimitKey.ATTACHMENTS, attachments),
                    Triple(StorageCategory.OFFLINE_MESSAGES, StorageLimitKey.OFFLINE_MESSAGES, offline),
                )) {
                    if (mib == 0) continue
                    var changed = false
                    try {
                        val owner = store()
                        val reconciler = StorageQuotaReconciler(owner::plan) { section, id, check ->
                            removeIfIdle { owner.remove(section, id, check) }.also { if (it) changed = true }
                        }
                        reconciler.trim(category, mib * StorageLimits.BYTES_PER_MIB) {
                            readers.get() == 0 && writes.value == revision && preferences.getConfig().storageLimits.value(key) == mib
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Incomplete accounting or an unavailable database cannot authorize eviction.
                        // A later remote write, settings change or process start retries from a fresh plan.
                    } finally {
                        if (changed) completedChanges.update { it + 1 }
                    }
                }
            }
        }
    }
}

internal class StorageQuotaReconciler(
    private val plan: suspend (StorageCategory, Int, Long) -> MailQuotaPlan,
    private val remove: suspend (StorageCategory, String, () -> Boolean) -> Boolean,
) {
    suspend fun trim(category: StorageCategory, targetBytes: Long, stillAllowed: () -> Boolean) {
        require(targetBytes > 0)
        while (stillAllowed()) {
            val batch = plan(category, 32, targetBytes)
            var excess = batch.eligibleBytes - targetBytes
            if (excess <= 0) return
            var progress = false
            for (candidate in batch.candidates) {
                val bytes = candidate.bytes ?: continue
                if (bytes <= 0 || !candidate.removable) continue
                if (!stillAllowed()) return
                if (remove(category, candidate.id, stillAllowed)) {
                    excess -= bytes
                    progress = true
                    if (excess <= 0) return
                }
            }
            if (!progress) return
        }
    }
}
