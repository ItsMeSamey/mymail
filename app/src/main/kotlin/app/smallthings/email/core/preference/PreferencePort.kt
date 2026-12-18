package app.smallthings.email.core.preference

import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/** One admission monitor per typed Android owner. The storage journal
 * remains authoritative; never take its provider monitor under this one. */
internal class PreferencePort<T>(
    private val target: PreferenceScope,
    private val writes: PendingPreferenceWrites,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<T>,
    private val read: (Storage) -> T,
    private val encode: (StorageEditor, T) -> Unit,
    private val policyKeys: Set<String> = emptySet(),
    private val normalize: (T) -> T = { it },
    private val onReload: (T) -> Unit = {},
) {
    fun save(next: T) = synchronized(this) { admit(read(writes.snapshot()), next) }
    fun saveChanges(previous: T, next: T) = synchronized(this) { admit(previous, next) }

    private fun admit(previous: T, next: T) {
        writes.admit(normalize(previous), normalize(next), encode, policyKeys)
        reload()
        writes.scheduleFlush(scope, dispatcher)
    }

    private fun reload() {
        state.value = read(writes.snapshot()).also(onReload)
    }

    fun receive(source: PreferenceScope) {
        if (source != PreferenceScope.ALL && source != target) return
        writes.refreshCommitted()
        synchronized(this) { reload() }
    }
}
