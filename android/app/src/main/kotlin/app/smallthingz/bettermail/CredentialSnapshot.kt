package app.smallthingz.bettermail

import org.json.JSONArray
import org.json.JSONObject

internal typealias CredentialId = Pair<String, String>

/** One writer per device. Legacy rows start at zero; sorted source order wins a tie. */
internal class CredentialSnapshot(snapshots: List<ByteArray>) {
    private val rows = linkedMapOf<CredentialId, JSONObject>()
    private val revisions = mutableMapOf<CredentialId, Long>()

    init {
        snapshots.forEach(::read)
    }

    private fun read(bytes: ByteArray) {
        val doc = document(bytes)
        val incoming = parse(doc)
        val removed = doc.optJSONArray("removed")
        // Keep every exact raw revision/tombstone key, but never allow two
        // raw keys to identify the same native cache owner across writers.
        compatibleOwners(revisions.keys + incoming.map(::id) +
            (removed?.let { rows -> List(rows.length()) { id(rows.getJSONObject(it)) } } ?: emptyList()))
        val seen = mutableSetOf<CredentialId>()
        fun apply(row: JSONObject, deleted: Boolean) {
            val key = id(row)
            require(seen.add(key))
            val rev = when (val value = row.remove(REV)) {
                null -> 0L
                is Int -> value.toLong()
                is Long -> value
                else -> error("Invalid revision")
            }
            require(rev in 0 until Long.MAX_VALUE && (!deleted || rev > 0 && !row.has("password") && !row.has("refresh")))
            if (rev <= (revisions[key] ?: -1L)) return
            revisions[key] = rev
            if (deleted) rows.remove(key) else rows[key] = row
        }
        incoming.forEach { apply(it, false) }
        if (removed != null) for (i in 0 until removed.length()) apply(removed.getJSONObject(i), true)
    }

    fun missing(local: List<JSONObject>): Set<CredentialId> {
        val saved = saved(local)
        compatibleOwners(revisions.keys + saved.keys)
        return saved.keys - revisions.keys
    }

    fun merge(local: List<JSONObject>): List<JSONObject> {
        val localIds = uniqueLocal(local)
        compatibleOwners(revisions.keys + localIds)
        val remaining = rows.toMutableMap()
        return local.mapNotNull { item ->
            val key = id(item)
            remaining.remove(key) ?: item.takeIf { key !in revisions || item.has("pending") }
        } + remaining.values
    }

    /** A lost reply is reconciled only against the exact original own
     * writer document. Later local edits are not acknowledged by old bytes. */
    fun acknowledged(local:List<JSONObject>,original:Set<CredentialId>):Set<CredentialId>{
        val saved=saved(local)
        compatibleOwners(revisions.keys+uniqueLocal(local)+original)
        return original.filterTo(mutableSetOf()){key->
            key in revisions && rows[key]?.toString()==saved[key]?.toString()
        }
    }

    /** Change only dirty owners. Retrying an acknowledged write must not advance its revision. */
    fun publish(local: List<JSONObject>, dirty: Set<CredentialId>): ByteArray {
        val saved = saved(local)
        // Validate every dirty and historical original before advancing
        // even one revision. A relabelled key must not become a tombstone
        // for one raw spelling and a new credential for another.
        compatibleOwners(revisions.keys + uniqueLocal(local) + dirty)
        for (key in dirty) {
            val row = saved[key]
            if (row?.toString() == rows[key]?.toString()) continue
            val rev = revisions[key] ?: 0L
            require(rev < Long.MAX_VALUE - 1)
            revisions[key] = rev + 1
            if (row == null) rows.remove(key) else rows[key] = row
        }
        require(rows.size <= 64)
        val accounts = JSONArray()
        val removed = JSONArray()
        for ((key, revision) in revisions) {
            val row = rows[key]
            val copy = if (row == null) JSONObject().put("host", key.first).put("user", key.second)
                else JSONObject(row.toString())
            if (revision > 0) copy.put(REV, revision)
            (if (row == null) removed else accounts).put(copy)
        }
        return JSONObject().put("format", FORMAT).put("version", 1).put("accounts", accounts)
            .put("removed", removed).toString().toByteArray()
    }

    companion object {
        private const val FORMAT = "bettermail-credentials"
        private const val REV = "_bmRevision"
        private fun field(row: JSONObject, key: String): String {
            val value = requireNotNull(row.opt(key) as? String) { "Invalid credential" }
            require(value.isNotEmpty() && (key == "password" || value.isNotBlank()) &&
                value.toByteArray().size <= 4096 && value.none { it.isISOControl() })
            return value
        }
        // Raw protocol identity remains unchanged: old snapshots and tombstones
        // use the exact strings. Only the collision fence uses native semantics
        // from mail-client/cache.rs: trim Rust Unicode White_Space, then ASCII
        // lower-case host only. Kotlin trim/lowercase(Locale) are not equivalent.
        fun id(row: JSONObject) = field(row, "host") to field(row, "user")

        private fun rustWhitespace(c: Char): Boolean = c in '\u0009'..'\u000d' ||
            c == '\u0020' || c == '\u0085' || c == '\u00a0' || c == '\u1680' ||
            c in '\u2000'..'\u200a' || c == '\u2028' || c == '\u2029' ||
            c == '\u202f' || c == '\u205f' || c == '\u3000'

        private fun nativeOwner(raw: CredentialId): CredentialId {
            require(listOf(raw.first, raw.second).all { value ->
                value.isNotEmpty() && value.toByteArray().size <= 4096 && value.none { it.isISOControl() }
            }) { "Invalid credential identity" }
            val host = raw.first.trim(::rustWhitespace).map { c ->
                if (c in 'A'..'Z') c.lowercaseChar() else c
            }.joinToString("")
            val user = raw.second.trim(::rustWhitespace)
            require(host.isNotEmpty() && user.isNotEmpty()) { "Invalid credential identity" }
            return host to user
        }

        private fun compatibleOwners(ids: Iterable<CredentialId>) {
            val seen = HashMap<CredentialId, CredentialId>()
            for (raw in ids) {
                val native = nativeOwner(raw)
                val prior = seen.putIfAbsent(native, raw)
                require(prior == null || prior == raw) { "Ambiguous credential owner" }
            }
        }

        private fun uniqueLocal(items: List<JSONObject>): List<CredentialId> {
            val ids = items.map(::id)
            require(ids.toSet().size == ids.size) { "Duplicate credential owner" }
            compatibleOwners(ids)
            return ids
        }

        fun saved(items: List<JSONObject>): Map<CredentialId, JSONObject> {
            uniqueLocal(items)
            return items.filter { it.has("password") || it.has("refresh") }.associateBy(::id)
        }
        fun changed(before: List<JSONObject>, after: List<JSONObject>): Set<CredentialId> {
            val old = saved(before)
            val next = saved(after)
            compatibleOwners(old.keys + next.keys)
            return (old.keys + next.keys).filterTo(mutableSetOf()) { old[it]?.toString() != next[it]?.toString() }
        }

        private fun document(bytes: ByteArray): JSONObject {
            require(bytes.size <= 256 * 1024)
            val doc = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            require(doc.opt("format") == FORMAT && doc.opt("version") == 1)
            return doc
        }

        private fun parse(doc: JSONObject): List<JSONObject> {
            val values = doc.getJSONArray("accounts")
            require(values.length() <= 64)
            val seen = mutableSetOf<CredentialId>()
            val accounts = List(values.length()) { index ->
                val row = values.getJSONObject(index)
                require(!row.has("pending") && seen.add(id(row)))
                if (row.has("refresh")) {
                    field(row, "refresh")
                    field(row, "clientId")
                } else field(row, "password")
                row
            }
            compatibleOwners(seen)
            return accounts
        }

        data class PortableImport(val accounts: List<JSONObject>, val added: Int, val same: Int,
                                  val conflicts: Int)

        /** Portable files are strict UTF-8 JSON, independent of app package.
         * Reject ambiguous duplicate keys and non-JSON syntax before mapping
         * original provider fields through the existing validated schema. */
        private fun portableDocument(bytes: ByteArray): JSONObject {
            require(bytes.size <= 256 * 1024)
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            android.util.JsonReader(java.io.StringReader(text)).use { reader ->
                reader.isLenient = false
                fun value(depth: Int) {
                    require(depth <= 64)
                    when (reader.peek()) {
                        android.util.JsonToken.BEGIN_OBJECT -> {
                            reader.beginObject()
                            val fields = HashSet<String>()
                            while (reader.hasNext()) {
                                require(fields.add(reader.nextName()))
                                value(depth + 1)
                            }
                            reader.endObject()
                        }
                        android.util.JsonToken.BEGIN_ARRAY -> {
                            reader.beginArray()
                            while (reader.hasNext()) value(depth + 1)
                            reader.endArray()
                        }
                        android.util.JsonToken.STRING, android.util.JsonToken.NUMBER -> reader.nextString()
                        android.util.JsonToken.BOOLEAN -> reader.nextBoolean()
                        android.util.JsonToken.NULL -> reader.nextNull()
                        else -> error("Invalid credential JSON")
                    }
                }
                value(0)
                require(reader.peek() == android.util.JsonToken.END_DOCUMENT)
            }
            return document(bytes)
        }

        /** Portable restore never replaces any existing local owner. */
        fun importAbsent(bytes: ByteArray, local: List<JSONObject>): PortableImport {
            return mergePortable(portableDocument(bytes), local)
        }

        data class Recovery(val accounts: List<JSONObject>, val added: Int, val same: Int,
                            val conflicts: Int, val retained: Int)
        fun recoverAbsent(bytes: ByteArray, local: List<JSONObject>): Recovery {
            val doc = portableDocument(bytes)
            val retained = when (val count = doc.opt("recoveryRetained")) {
                null -> 0
                is Int -> count.also { require(it in 0..64) }
                else -> error("Invalid retained account count")
            }
            val merged = mergePortable(doc, local)
            return Recovery(merged.accounts, merged.added, merged.same, merged.conflicts, retained)
        }

        private fun mergePortable(doc: JSONObject, local: List<JSONObject>): PortableImport {
            val parsed = parse(doc)
            val existing = uniqueLocal(local).map(::nativeOwner).zip(local).toMap()
            var same = 0
            var conflicts = 0
            val added = parsed.mapNotNull { row ->
                row.remove(REV)
                val current = existing[nativeOwner(id(row))]
                if (current == null) row
                else {
                    if (sameJson(current, row)) same++ else conflicts++
                    null
                }
            }
            return PortableImport(local + added, added.size, same, conflicts)
        }

        private fun sameJson(a: Any?, b: Any?): Boolean = when {
            a is JSONObject && b is JSONObject -> {
                val keys = a.keys().asSequence().toSet()
                keys == b.keys().asSequence().toSet() && keys.all { sameJson(a.opt(it), b.opt(it)) }
            }
            a is JSONArray && b is JSONArray -> a.length() == b.length() &&
                (0 until a.length()).all { sameJson(a.opt(it), b.opt(it)) }
            else -> a == b
        }


    }
}
