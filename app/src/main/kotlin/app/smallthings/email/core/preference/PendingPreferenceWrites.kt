package app.smallthings.email.core.preference

import app.smallthings.email.core.preference.display.coreSettings.withDisplayCoreWrite
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger

/** Orders asynchronous typed edits and general settings imports for one storage provider. */
class PendingPreferenceWrites(
    private val storageProvider: StorageProvider,
    private val logger: Logger,
) {
    private data class Edit(val revision: Long, val value: String?)

    private val lock = Any()
    private var committed = storageProvider.storage
    private var storageGeneration = 0L
    private var revision = 0L
    private var importingKeys: Set<String> = emptySet()
    private val pending = mutableMapOf<String, Edit>()

    internal fun snapshot(): Storage {
        val (stored, edits) = synchronized(lock) { committed to pending.toMap() }
        if (edits.isEmpty()) return stored
        return PreferenceStorageOverlay(stored, edits.mapValues { (_, edit) -> edit.value }, logger)
    }

    internal fun <T> admit(
        previous: T,
        next: T,
        encode: (StorageEditor, T) -> Unit,
        policyKeys: Set<String>,
    ) {
        val oldValues = record(previous, encode)
        val newValues = record(next, encode)
        synchronized(lock) {
            val changed = newValues.filter { (key, value) ->
                oldValues[key] != value ||
                    (key in policyKeys && effectiveValue(key) != value)
            }
            if (changed.isEmpty()) return
            val admitted = ++revision
            changed.forEach { (key, value) -> pending[key] = Edit(admitted, value) }
        }
    }

    /** A native stale-choice check. Unconditional writes continue to use normal revision ordering. */
    internal fun <T> admitChoiceIfCurrent(
        key: String,
        expectedRaw: String?,
        next: T,
        encode: (StorageEditor, T) -> Unit,
    ) {
        val value = checkNotNull(record(next, encode)[key])
        synchronized(lock) {
            if (key in importingKeys || effectiveValue(key) != expectedRaw) return
            pending[key] = Edit(++revision, value)
        }
    }

    private fun effectiveValue(key: String): String? {
        val edit = pending[key]
        return if (edit == null) committed.getStringOrNull(key) else edit.value
    }

    fun scheduleFlush(scope: CoroutineScope, dispatcher: CoroutineDispatcher) {
        if (synchronized(lock) { pending.isEmpty() }) return
        // An immediate dispatcher could otherwise enter the provider monitor on the admitting thread.
        val background = if (dispatcher.isDispatchNeeded(scope.coroutineContext)) dispatcher else Dispatchers.IO
        scope.launch(background) { flush() }
    }

    internal fun flush(): Boolean {
        val saved = try {
            storageProvider.withDisplayCoreWrite(::commitPending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!saved) logger.warn("PendingPreferenceWrites") { "Could not save typed preferences" }
        return saved
    }

    private fun commitPending(): Boolean {
        val batch = synchronized(lock) { pending.toMap() }
        if (batch.isEmpty()) return true

        val editor = storageProvider.createStorageEditor()
        batch.forEach { (key, edit) -> editor.putString(key, edit.value) }
        if (!editor.commit()) return false

        refreshCommitted {
            batch.forEach { (key, edit) ->
                if (pending[key] == edit) pending.remove(key)
            }
        }
        return true
    }

    fun commitImport(keys: Set<String>, commit: () -> Boolean, onCommitted: () -> Unit): Boolean =
        storageProvider.withDisplayCoreWrite {
            val watermark = synchronized(lock) {
                importingKeys = keys.toSet()
                revision
            }
            try {
                if (!commit()) return@withDisplayCoreWrite false
                refreshCommitted {
                    keys.forEach { key ->
                        if (pending[key]?.revision?.let { it <= watermark } == true) pending.remove(key)
                    }
                }
            } finally {
                synchronized(lock) { importingKeys = emptySet() }
            }
            onCommitted()
            true
        }

    // Broker callers can announce compatible editors outside this journal. Read the provider's
    // initialized RAM snapshot without holding the journal lock and never replace a newer snapshot.
    internal fun refreshCommitted() = refreshCommitted {}

    private fun refreshCommitted(onRefreshed: () -> Unit) {
        while (true) {
            val generation = synchronized(lock) { storageGeneration }
            val stored = storageProvider.storage
            synchronized(lock) {
                if (generation == storageGeneration) {
                    if (committed !== stored) {
                        committed = stored
                        storageGeneration++
                    }
                    onRefreshed()
                    return
                }
            }
        }
    }

    private fun <T> record(config: T, encode: (StorageEditor, T) -> Unit): Map<String, String?> =
        RecordingPreferenceEditor().apply { encode(this, config) }.values
}

private class RecordingPreferenceEditor : StorageEditor {
    val values = mutableMapOf<String, String?>()

    override fun putBoolean(key: String, value: Boolean): StorageEditor = putString(key, value.toString())
    override fun putInt(key: String, value: Int): StorageEditor = putString(key, value.toString())
    override fun putLong(key: String, value: Long): StorageEditor = putString(key, value.toString())
    override fun putString(key: String, value: String?): StorageEditor = apply { values[key] = value }
    override fun remove(key: String): StorageEditor = putString(key, null)
    override fun commit(): Boolean = error("Preference encoders only stage values")
}

private class PreferenceStorageOverlay(
    private val committed: Storage,
    private val edits: Map<String, String?>,
    logger: Logger,
) : Storage {
    private val pending = InMemoryStorage(edits.mapNotNull { (key, value) -> value?.let { key to it } }.toMap(), logger)

    private fun source(key: String): Storage = if (key in edits) pending else committed

    override fun isEmpty(): Boolean = getAll().isEmpty()
    override fun contains(key: String): Boolean = source(key).contains(key)
    override fun getAll(): Map<String, String> = (committed.getAll() - edits.keys) + pending.getAll()
    override fun getBoolean(key: String, defValue: Boolean): Boolean = source(key).getBoolean(key, defValue)
    override fun getInt(key: String, defValue: Int): Int = source(key).getInt(key, defValue)
    override fun getLong(key: String, defValue: Long): Long = source(key).getLong(key, defValue)
    override fun getString(key: String): String = source(key).getString(key)
    override fun getStringOrDefault(key: String, defValue: String): String = source(key).getStringOrDefault(key, defValue)
    override fun getStringOrNull(key: String): String? = source(key).getStringOrNull(key)
}
