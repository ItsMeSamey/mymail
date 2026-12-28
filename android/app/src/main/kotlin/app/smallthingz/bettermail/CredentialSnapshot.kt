package app.smallthingz.bettermail

import org.json.JSONArray
import org.json.JSONObject

internal typealias CredentialId = Pair<String, String>

/** One writer per platform. Legacy rows start at zero. Android wins a tie. */
internal class CredentialSnapshot(android: ByteArray?, desktop: ByteArray?) {
    private val rows = linkedMapOf<CredentialId, JSONObject>()
    private val revisions = mutableMapOf<CredentialId, Long>()

    init {
        if (android != null) read(android, true)
        if (desktop != null) read(desktop, false)
    }

    private fun read(bytes: ByteArray, android: Boolean) {
        val doc = document(bytes)
        val incoming = parse(doc)
        val removed = if (android) doc.optJSONArray("removed") else null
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

    fun missing(local: List<JSONObject>) = saved(local).keys - revisions.keys

    fun merge(local: List<JSONObject>): List<JSONObject> {
        val remaining = rows.toMutableMap()
        return local.mapNotNull { item ->
            val key = id(item)
            remaining.remove(key) ?: item.takeIf { key !in revisions || item.has("pending") }
        } + remaining.values
    }

    /** Change only dirty owners. Retrying an acknowledged write must not advance its revision. */
    fun publish(local: List<JSONObject>, dirty: Set<CredentialId>): ByteArray {
        val saved = saved(local)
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
        fun id(row: JSONObject) = field(row, "host") to field(row, "user")
        fun saved(items: List<JSONObject>) = items.filter { it.has("password") || it.has("refresh") }.associateBy(::id)
        fun changed(before: List<JSONObject>, after: List<JSONObject>): Set<CredentialId> {
            val old = saved(before)
            val next = saved(after)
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
            return List(values.length()) { index ->
                val row = values.getJSONObject(index)
                require(!row.has("pending") && seen.add(id(row)))
                if (row.has("refresh")) {
                    field(row, "refresh")
                    field(row, "clientId")
                } else field(row, "password")
                row
            }
        }

        fun importFile(bytes: ByteArray, local: List<JSONObject>): List<JSONObject> {
            val imported = parse(document(bytes)).onEach { it.remove(REV) }.associateBy(::id).toMutableMap()
            return local.map { imported.remove(id(it)) ?: it } + imported.values
        }
    }
}
