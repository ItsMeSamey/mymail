package app.smallthings.email.compat.html.cleaner

import android.content.Context
import android.os.StatFs
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object RenderedMessageCache {
    data class Entry(val id: String, val bytes: Long, val removalHandle: String?)
    private class Backend(val files: ProjectionFiles, val installedRevision: Long, val limit: () -> Long)
    internal class Ticket internal constructor(
        val address: ProjectionRecord.Address, val epoch: Long, val selectionEpoch: Long,
        val revisionEpoch: Long,
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutations = MutableStateFlow(0L)
    val revisions = mutations.asStateFlow()

    /** Installed only by isolated instrumentation. Fixed phase names have no source data. */
    @Volatile internal var observeForQa: ((String) -> Unit)? = null
    private val revisionEpoch = AtomicLong()
    private val writing = AtomicBoolean()
    private val writingWire = AtomicBoolean()
    @Volatile private var backend: Backend? = null
    @Volatile private var opening: CompletableDeferred<Backend?>? = null

    private suspend fun opened(): Backend? = backend ?: opening?.await()

    private suspend fun requiredFiles() = opened()?.files ?: throw IOException("Rendered cache unavailable")

    suspend fun awaitEnabled(): Boolean = opened()?.let { it.limit() > 0 && it.files.enabled } == true

    val enabled: Boolean get() = backend?.let { it.limit() > 0 && it.files.enabled } == true

    fun hasRecord(account: String, folder: Long, id: Long, uid: String): Boolean =
        enabled && backend?.files?.hasRecord(ProjectionRecord.fileName(account, folder, id, uid)) == true

    fun cacheDirectory(context: Context): File = cacheDirectory(context.cacheDir)
    fun cacheDirectory(cacheDir: File): File = File(cacheDir, "reader-projections")

    @Synchronized fun start(context: Context, settings: () -> NetworkSettingsPreferenceManager, accounts: () -> Set<String>) {
        if (opening != null) return
        val ready = CompletableDeferred<Backend?>()
        opening = ready
        scope.launch {
          try {
            val app = context.applicationContext
            val directory = cacheDirectory(app)
            val config = settings()
            fun limit() = config.getConfig().storageLimits.value(StorageLimitKey.RENDERED_MESSAGES) * 1048576L
            val bytes = limit()
            val files = ProjectionFiles(directory, bytes, StatFs(app.cacheDir.path).blockSizeLong) {
                mutations.update { it + 1 }
            }
            @Suppress("DEPRECATION")
            val revision = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            val store = Backend(files, revision, ::limit)
            backend = store
            ready.complete(store)
            if (directory.isDirectory) {
                files.trim(bytes)
                // Orphan cleanup is independent of ongoing preference observation.
                scope.launch {
                    try { files.removeMissingAccounts(accounts().mapTo(mutableSetOf(), ProjectionRecord::accountPrefix)) }
                    catch (_: IOException) { /* The next startup can retry. */ }
                    catch (_: SecurityException) { /* Private storage is unavailable. */ }
                }
            }
            config.getConfigFlow().map { it.storageLimits.value(StorageLimitKey.RENDERED_MESSAGES) * 1048576L }
                .distinctUntilChanged().collect(::setLimitBytes)
          } catch (_: IOException) {
              // A full or unavailable cache leaves ordinary rendering available.
          } catch (_: SecurityException) {
              // Android has made the private cache area unavailable.
          } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
              // No stable installed application revision was available for admission.
          } finally {
              ready.complete(null)
          }
        }
    }

    fun ticket(owner: ReaderHtmlCache.ProjectionOwner, style: ReaderHtmlCache.ProjectionStyle, source: String): Ticket? {
        val store = backend ?: return null
        if (store.limit() <= 0 || !store.files.enabled || owner.epoch != ReaderHtmlCache.shared.currentProjectionEpoch()) return null
        if (source.contains("data:", ignoreCase = true) || source.contains("cid:", ignoreCase = true) ||
            source.contains("content://", ignoreCase = true) || source.contains("file://", ignoreCase = true)) return null
        val epoch = store.files.epoch
        val fence = revisionEpoch.get()
        val address = ProjectionRecord.address(owner, style, source, store.installedRevision)
        return Ticket(address, epoch, owner.epoch, fence)
    }

    fun canonicalAddress(owner: ReaderHtmlCache.Message, policy: HtmlDisplayPolicy, raw: String, digest: String? = null): ProjectionRecord.Address? {
        val store = backend ?: return null
        if (!enabled || owner.canonicalRoot <= 0 || owner.generation != owner.cache.currentGeneration() ||
            raw.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX) return null
        return ProjectionRecord.canonicalAddress(owner, owner.canonicalRoot, policy, digest ?: owner.cache.contentDigest(raw), store.installedRevision)
    }

    fun readCanonical(owner: ReaderHtmlCache.Message, policy: HtmlDisplayPolicy, raw: String, digest: String): String? {
        if (raw.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX) return null
        val store = backend ?: return null
        val epoch = store.files.epoch
        val fence = revisionEpoch.get()
        if (!enabled || !hasRecord(owner.account, owner.folder, owner.id, owner.uid)) return null
        val key = canonicalAddress(owner, policy, raw, digest) ?: return null
        return store.files.read(epoch, key, canonical = true)?.html?.takeIf {
            enabled && store.files.epoch == epoch && revisionEpoch.get() == fence && owner.generation == owner.cache.currentGeneration()
        }?.also { observeForQa?.invoke("canonical-hit") }
    }

    private fun current(ticket: Ticket) = ticket.selectionEpoch == ReaderHtmlCache.shared.currentProjectionEpoch() &&
        ticket.revisionEpoch == revisionEpoch.get() && backend?.files?.epoch == ticket.epoch && enabled

    fun read(ticket: Ticket): ReaderHtmlCache.ProjectionResult? {
        val store = backend ?: return null
        if (!current(ticket)) return null
        return store.files.read(ticket.epoch, ticket.address)?.takeIf { current(ticket) }
    }

    internal fun hasWire(ticket: Ticket): Boolean =
        current(ticket) && backend?.files?.hasWire(ticket.epoch, ticket.address) == true

    internal fun readWire(ticket: Ticket, width: Int, height: Int, density: Float, scale: Float,
                          dark: Boolean): org.smallthingz.blitz.EmailHtmlView.LayoutWire? {
        val store = backend ?: return null
        if (!current(ticket)) return null
        val bytes = store.files.readWire(ticket.epoch, ticket.address) ?: return null
        val wire = org.smallthingz.blitz.EmailHtmlView.LayoutWire.importRecord(bytes, ticket.address.signature,
            width, height, density, scale, dark) ?: return null
        return wire.takeIf { current(ticket) }
    }

    internal fun offerWire(ticket: Ticket, wire: org.smallthingz.blitz.EmailHtmlView.LayoutWire, scale: Float) {
        val store = backend ?: return
        if (!current(ticket) || !writingWire.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!current(ticket)) return@launch
                val packed = wire.exportRecord(ticket.address.signature, scale) ?: return@launch
                store.files.attachWire(ticket.epoch, ticket.address, packed) {
                    current(ticket) && store.limit() == store.files.limitBytes
                }
            } finally { writingWire.set(false) }
        }
    }

    /** A folder worker awaits its bounded store before continuing to the next row. */
    fun storeAhead(ticket: Ticket, result: ReaderHtmlCache.ProjectionResult, canonicalAddress: ProjectionRecord.Address?, canonicalHtml: String, eligible: () -> Boolean): Boolean {
        val store = backend ?: return false
        if (!current(ticket) || !eligible()) return false
        val projected = ProjectionRecord.encode(ticket.address, result) ?: return false
        if (!current(ticket) || !eligible()) return false
        val canonical = canonicalAddress?.takeIf { it.fileName == ticket.address.fileName }?.let {
            ProjectionRecord.encode(it, ReaderHtmlCache.ProjectionResult(canonicalHtml, false))
        }
        val record = if (canonical == null) projected else ProjectionRecord.combine(projected, canonical)
        store.files.admitLimit(store.limit())
        val stored = store.files.write(ticket.epoch, ticket.address, record, ahead = true) {
            current(ticket) && eligible() && store.limit() == store.files.limitBytes
        }
        if (stored) observeForQa?.invoke("ahead-store")
        return stored
    }

    /** Drop another optional write rather than queueing a mailbox of uncompressed projections. */
    fun offer(ticket: Ticket, result: ReaderHtmlCache.ProjectionResult, eligible: () -> Boolean = { true }) {
        val store = backend ?: return
        if (!current(ticket) || !eligible() || !writing.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!current(ticket) || !eligible() || store.files.epoch != ticket.epoch) return@launch
                val record = ProjectionRecord.encode(ticket.address, result) ?: return@launch
                store.files.admitLimit(store.limit())
                val stored = store.files.write(ticket.epoch, ticket.address, record) {
                    current(ticket) && eligible() && store.limit() == store.files.limitBytes
                }
                if (stored) observeForQa?.invoke("disk-store")
            } finally {
                writing.set(false)
            }
        }
    }

    /** Account deletion also sweeps files left by a process exit on the next startup. */
    fun removeAccount(account: String) {
        revisionEpoch.incrementAndGet()
        scope.launch {
            try { opened()?.files?.remove(ProjectionRecord.accountPrefix(account)) }
            catch (_: IOException) { /* The next startup retries orphan cleanup. */ }
        }
    }

    fun invalidateDisplayPolicy() {
        revisionEpoch.incrementAndGet()
        scope.launch {
            try { opened()?.files?.remove() }
            catch (_: IOException) { /* Each read still requires its current display signature. */ }
        }
    }

    fun setLimitBytes(bytes: Long) {
        backend?.files?.trim(bytes)
    }
    suspend fun snapshotBytes(): Long = withContext(Dispatchers.IO) {
        requiredFiles().bytes()
    }
    suspend fun page(after: String?, limit: Int): List<Entry> = withContext(Dispatchers.IO) {
        requiredFiles().page(after, limit).map { Entry(it.id, it.bytes, it.removalHandle) }
    }
    suspend fun removeEntry(token: String): Boolean = withContext(Dispatchers.IO) {
        requiredFiles().removeEntry(token).also { removed ->
            if (removed) revisionEpoch.incrementAndGet()
        }
    }
    suspend fun clear() = withContext(Dispatchers.IO) {
        revisionEpoch.incrementAndGet()
        requiredFiles().remove()
    }
    internal fun retainFolder(account: String, folder: Long, keep: Set<String>) {
        try { backend?.files?.retainAhead(ProjectionRecord.folderPrefix(account, folder), keep) }
        catch (_: IOException) { /* Retry at the next eligible folder snapshot. */ }
    }
}
