package app.smallthingz.bettermail

import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified page indexes are handles in that particular native page, never
 * indexes into the mutable account list. Resolve stable page-owned account,
 * folder, and record identities before any cache or native mutation.
 */
internal object UnifiedMailboxRoute {
    data class Source(val index: Int, val owner: Pair<String, String>, val value: JSONObject, val folderKey: String)
    data class Row(val owner: Pair<String, String>, val folderKey: String, val key: String, val pageIndex: Int, val rowId: Int)
    data class Captured(val source: Source, val rows: List<Row>, val destination: String?)
    data class Remapped(val folder: Int, val positions: List<Int>, val destination: Int?)
    class Admitted internal constructor(val record: JSONObject, val remapped: Remapped)

    private fun int(value: Any?): Int? = when (value) {
        is Int -> value.takeIf { it >= 0 }
        is Long -> value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        else -> null
    }
    private fun key(value: Any?): String? = (value as? String)
        ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
    fun owner(record: JSONObject?, canonical: Boolean = false): Pair<String, String>? {
        val host = key(record?.opt("host")) ?: return null
        val user = key(record?.opt("user")) ?: return null
        // Match native cache::identity: ASCII-only host folding, exact
        // trimmed user (no email case folding or locale alias).
        val normalized = host.trim().map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("") to user.trim()
        if (normalized.first.isEmpty() || normalized.second.isEmpty() ||
            canonical && normalized != (host to user)) return null
        return normalized
    }
    fun currentRecord(records: List<JSONObject>, wanted: Pair<String, String>): JSONObject? =
        records.singleOrNull { owner(it) == wanted }?.takeUnless { it.has("pending") }

    private fun entries(array: JSONArray?): List<JSONObject>? {
        if (array == null) return null
        val result = ArrayList<JSONObject>(array.length())
        for (i in 0 until array.length()) result.add(array.optJSONObject(i) ?: return null)
        return result
    }
    private fun folders(value: JSONObject): List<String>? {
        val rows = entries(value.optJSONArray("folders")) ?: return null
        val keys = rows.map { key(it.opt("key")) ?: return null }
        return keys.takeIf { it.distinct().size == it.size }
    }
    fun folderKey(value: JSONObject): String? {
        val keys = folders(value) ?: return null
        val index = int(value.opt("folder")) ?: return null
        return keys.getOrNull(index)
    }
    private data class OwnerEntry(val index: Int, val owner: Pair<String,String>, val value: JSONObject)
    private fun owners(view: JSONObject): List<OwnerEntry>? {
        if (view.opt("unified") != true) return null
        val entries = entries(view.optJSONArray("accountCounts")) ?: return null
        val parsed = entries.map { entry ->
            OwnerEntry(int(entry.opt("index")) ?: return null,
                owner(entry.optJSONObject("owner"), canonical = true) ?: return null, entry)
        }
        return parsed.takeIf { rows ->
            rows.map { it.index }.distinct().size == rows.size &&
                rows.map { it.owner }.distinct().size == rows.size
        }
    }
    fun ownersCurrent(view: JSONObject, records: List<JSONObject>): Boolean =
        owners(view)?.let { entries ->
            entries.isNotEmpty() && entries.all { currentRecord(records, it.owner) != null }
        } == true

    private fun source(view: JSONObject, entry: OwnerEntry): Source? {
        val key = folderKey(entry.value) ?: return null
        if (entry.value.opt("cached") == false) return null
        if (view.has("unifiedFolder")) {
            val selected = UnifiedFolders.current(view)
            if (selected != folderKey(view) ||
                UnifiedFolders.index(entry.value, selected) != int(entry.value.opt("folder"))) return null
        }
        return Source(entry.index, entry.owner, entry.value, key)
    }
    fun source(view: JSONObject, index: Int): Source? {
        val entry = owners(view)?.singleOrNull { it.index == index } ?: return null
        return source(view,entry)
    }
    fun source(view: JSONObject, wanted: Pair<String,String>): Source? {
        val entry = owners(view)?.singleOrNull { it.owner == wanted } ?: return null
        return source(view,entry)
    }
    // Metadata-only UI lookup can still display an owner without an inbox
    // snapshot; effect admission requires the complete source above.
    fun sourceMetadata(view: JSONObject, index: Int): JSONObject? =
        owners(view)?.singleOrNull { it.index == index }?.value

    private fun boundRow(view: JSONObject, row: JSONObject, source: Source): Row? {
        val rowId = int(row.opt("id")) ?: return null
        val index = int(row.opt("accountIndex")) ?: return null
        val folder = int(row.opt("folder")) ?: return null
        val rowKey = key(row.opt("key")) ?: return null
        val actual = view.optJSONArray("rows")?.optJSONObject(rowId) ?: return null
        if (int(actual.opt("id")) != rowId || int(actual.opt("accountIndex")) != index ||
            int(actual.opt("folder")) != folder || key(actual.opt("key")) != rowKey) return null
        if (source.index != index || int(source.value.opt("folder")) != folder) return null
        return Row(source.owner, source.folderKey, rowKey, index, rowId)
    }

    private fun authoritativeRow(view: JSONObject, row: JSONObject): Row? {
        val index = int(row.opt("accountIndex")) ?: return null
        val source = source(view, index) ?: return null
        val bound = boundRow(view, row, source) ?: return null
        val folder = int(source.value.opt("folder")) ?: return null
        val all = view.optJSONArray("rows") ?: return null
        // The bound position already matched. Refuse any second occurrence
        // in the same account/folder, including hidden or malformed siblings.
        for (i in 0 until all.length()) {
            val other = all.optJSONObject(i) ?: return null
            if (i != bound.rowId && int(other.opt("accountIndex")) == index &&
                int(other.opt("folder")) == folder &&
                other.opt("key") == bound.key) return null
        }
        return bound
    }
    fun row(view: JSONObject, row: JSONObject): Row? = authoritativeRow(view,row)
    fun row(view: JSONObject, rowId: Int): Row? =
        view.optJSONArray("rows")?.optJSONObject(rowId)?.let { authoritativeRow(view,it) }
    fun same(a: Row, b: Row): Boolean =
        a.owner == b.owner && a.folderKey == b.folderKey && a.key == b.key
    fun find(view: JSONObject, target: Row): Int? {
        val source = source(view,target.owner) ?: return null
        if (source.folderKey != target.folderKey) return null
        val folder = int(source.value.opt("folder")) ?: return null
        val rows = view.optJSONArray("rows") ?: return null
        // A refresh can renumber both accounts and messages. Validate the
        // new slot once, but keep scanning for duplicates or malformed rows.
        var match: Int? = null
        for (i in 0 until rows.length()) {
            val candidate = rows.optJSONObject(i) ?: return null
            if (candidate.opt("key") != target.key ||
                int(candidate.opt("accountIndex")) != source.index ||
                int(candidate.opt("folder")) != folder) continue
            if (match != null) return null
            val bound = boundRow(view, candidate, source) ?: return null
            if (bound.rowId != i || !same(bound, target)) return null
            match = i
        }
        return match
    }

    fun capture(view: JSONObject, targets: List<JSONObject>, destinationIndex: Any? = null): Captured? {
        val first = targets.firstOrNull() ?: return null
        val index = int(first.opt("accountIndex")) ?: return null
        val source = source(view, index) ?: return null
        val all = view.optJSONArray("rows") ?: return null
        if (targets.size > all.length()) return null
        val selected = HashMap<String, Int>(targets.size)
        val rows = targets.map {
            val bound = boundRow(view, it, source) ?: return null
            if (selected.put(bound.key, bound.rowId) != null) return null
            bound
        }
        // One pass over the original page. A matching key in another
        // account is normal, but a second position in this folder is not.
        val folder = int(source.value.opt("folder")) ?: return null
        for (i in 0 until all.length()) {
            val candidate = all.optJSONObject(i) ?: return null
            if (int(candidate.opt("accountIndex")) != index || int(candidate.opt("folder")) != folder) continue
            val candidateKey = candidate.opt("key") as? String ?: continue
            val position = selected[candidateKey] ?: continue
            if (position != i) return null
        }
        val destination = if (destinationIndex != null && destinationIndex != JSONObject.NULL) {
            val index = int(destinationIndex) ?: return null
            folders(source.value)?.getOrNull(index) ?: return null
        } else null
        if (destination == source.folderKey) return null
        return Captured(source,rows,destination)
    }

    fun batch(view: JSONObject, ids: Any?, keys: Any?, destinationIndex: Any?): Captured? {
        val indexes = ids as? JSONArray ?: return null
        val stable = keys as? JSONArray ?: return null
        val all = view.optJSONArray("rows") ?: return null
        if (indexes.length() !in 1..all.length() || indexes.length() != stable.length()) return null
        val targets = List(indexes.length()) { i ->
            val index = int(indexes.opt(i)) ?: return null
            val row = all.optJSONObject(index) ?: return null
            if (key(stable.opt(i)) != key(row.opt("key"))) return null
            row
        }
        return capture(view,targets,destinationIndex)
    }

    fun snapshotOwner(value: JSONObject): Pair<String,String>? {
        if (value.has("unified") && value.opt("unified") != false || value.has("error")) return null
        val owner = owner(value.optJSONObject("draftOwner"),canonical=true) ?: return null
        // Cache's authoritative persisted owner is independently an array
        // of two canonical values; don't trust a draftOwner label alone.
        val array = value.optJSONArray("owner") ?: return null
        if (array.length() != 2 || array.opt(0) != owner.first || array.opt(1) != owner.second) return null
        return owner
    }
    fun remap(captured: Captured, snapshot: JSONObject): Remapped? {
        if (snapshotOwner(snapshot) != captured.source.owner ||
            folderKey(snapshot) != captured.source.folderKey ||
            snapshot.opt("cached") != true || snapshot.opt("live") != false) return null
        val folder = int(snapshot.opt("folder")) ?: return null
        val rows = snapshot.optJSONArray("rows") ?: return null
        val wanted = HashMap<String, Int>(captured.rows.size)
        for (target in captured.rows) {
            val validKey = key(target.key) ?: return null
            if (wanted.put(validKey, -1) != null) return null
        }
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: return null
            val key = row.opt("key") as? String ?: continue
            val previous = wanted[key] ?: continue
            if (previous >= 0 || int(row.opt("id")) != i) return null
            wanted[key] = i
        }
        val positions = captured.rows.map { target ->
            wanted.getValue(target.key).takeIf { it >= 0 } ?: return null
        }
        val destination = captured.destination?.let { expected ->
            val keys = folders(snapshot) ?: return null
            keys.indices.singleOrNull { keys[it] == expected } ?: return null
        }
        if (destination == folder) return null
        return Remapped(folder,positions,destination)
    }

    // Actual worker-facing route admission. The account list can change
    // while the cache request is suspended; never reuse a numeric index or
    // old credential record when the response returns.
    suspend fun admit(captured: Captured, currentRecords: () -> List<JSONObject>,
                      openCache: suspend (JSONObject) -> JSONObject): Admitted? {
        val original = currentRecord(currentRecords(),captured.source.owner) ?: return null
        val snapshot = openCache(original)
        val remapped = remap(captured,snapshot) ?: return null
        val current = currentRecord(currentRecords(),captured.source.owner) ?: return null
        return Admitted(current,remapped)
    }
}

/** Worker-confined opaque identity; no wrapping generation or ABA. A
 * cancellation/old model may retire only its original admitted cache call.
 * Each real context-changing native page operation takes a fresh identity.
 */
internal class NativeMailboxEpoch {
    class Lease internal constructor()
    private var current: Lease? = null
    fun owns(lease: Lease?): Boolean = lease != null && current === lease
    fun enter(expected: Lease? = null, required: Boolean = false, changesContext: Boolean = true): Lease? {
        if (required && !owns(expected)) return null
        if (changesContext || current == null) current = Lease()
        return current
    }
}
