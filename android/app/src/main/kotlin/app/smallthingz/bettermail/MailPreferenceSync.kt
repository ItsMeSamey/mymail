package app.smallthingz.bettermail

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader

internal const val SETTINGS_RESOURCE = "account-only-v1:bettermail-settings"

internal fun syncMailPreferences(
    context: Context, account: String, owners: List<Pair<String, String>>,
    read: (String) -> String?, write: (String, String) -> Unit
): Boolean {
    val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    val intervals = context.getSharedPreferences("mail.preferences", Context.MODE_PRIVATE)
    val baseline = context.getSharedPreferences("mail.sync.$account", Context.MODE_PRIVATE)
    var changed = false
    val keys = mutableMapOf("theme" to "theme", "textSize" to "font", "names" to "names", "lines" to "lines",
        "swipeLeft" to "left", "swipeRight" to "right", "pageOrder" to "pageOrder")
    val folders = mutableMapOf<String, String>()
    val profiles = mutableMapOf<String, MailAccountPreferences>()
    for ((host, user) in owners) {
        if (host.isBlank() || host.trim().equals("maildir", ignoreCase = true) || user.isBlank()) continue
        val prefs = MailAccountPreferences(context, host, user)
        val id = prefs.id
        profiles["label.$id"] = prefs
        profiles["avatar.$id"] = prefs
        keys["refresh.$id"] = "$id.refresh"
        folders["folders.$id"] = "$id.hidden"
    }
    fun scalar(field: String): Int? {
        val store = if (field.endsWith(".refresh")) intervals else appearance
        return if (store.contains(field)) store.getInt(field, 0) else null
    }
    fun hidden(field: String) = intervals.getStringSet(field, null)?.toSet()
    // Capture every local choice before the first provider call. A first sync
    // may otherwise treat an edit made during an earlier read as an old default.
    val initial = keys.mapValues { scalar(it.value) }
    val initialFolders = folders.mapValues { hidden(it.value) }
    val initialProfiles = profiles.mapValues { (key, prefs) ->
        if (key.startsWith("avatar.")) prefs.avatar else prefs.label
    }
    for ((key, field) in folders) {
        val local = initialFolders[key]
        val previous = baseline.getStringSet(key, null)
        fun merge(remote: Set<String>?) = when {
            local == null -> remote
            remote == null -> local
            previous == null -> remote
            else -> (remote - (previous - local)) + (local - previous)
        }
        val raw = read(key)
        var remote = if (raw == null) null else decodeFolders(raw) ?: continue
        var next = merge(remote) ?: continue
        if (next != remote) {
            // Rebase pending folder edits on changes that reached the provider
            // during this pass. The provider does not offer a conditional put.
            val latest = read(key)
            if (latest != raw) {
                remote = if (latest == null) null else decodeFolders(latest) ?: continue
                next = merge(remote) ?: continue
            }
        }
        if (next.size > 480 || !next.all(folderDigest::matches)) continue
        if (hidden(field) != local) {
            if (previous == null) baseline.edit().putStringSet(key, local.orEmpty()).apply()
            continue
        }
        if (next != remote) write(key, JSONArray(next.sorted()).toString())
        val unchanged = hidden(field) == local
        if (next != local && unchanged) {
            intervals.edit().putStringSet(field, next).apply()
            changed = true
        }
        // If the user edited the list in flight, the next merge must diff
        // against the list they saw. Unseen remote additions are not removals.
        baseline.edit().putStringSet(key, if (unchanged) next else local.orEmpty()).apply()
    }
    for ((key, field) in keys) {
        val source = if (key.startsWith("refresh.")) intervals else appearance
        fun encode(value: Int) = if (key == "names") (value == 1).toString() else value.toString()
        fun decode(raw: String): Int? = when (key) {
            "lines" -> raw.toIntOrNull()?.takeIf { it == 2 || it == 3 }
            "swipeLeft", "swipeRight", "pageOrder" -> raw.toIntOrNull()?.takeIf { it in 0..4 }
            "theme" -> raw.toIntOrNull()?.takeIf { it == -1 || it == 1 || it == 2 }
            "textSize" -> raw.toIntOrNull()?.takeIf { it in 80..160 }
            "names" -> raw.toBooleanStrictOrNull()?.let { if (it) 1 else 0 }
            else -> raw.toIntOrNull()?.takeIf { it in 0..1440 }
        }
        val before = initial[key]
        val local = before?.let(::encode)
        val previous = baseline.getString(key, null)
        val remote = read(key)
        if (remote != null && decode(remote) == null) continue
        val value = if (local != null && (remote == null || previous != null && previous != local)) local else remote
        val next = decode(value ?: continue) ?: continue
        if (scalar(field) != before) {
            if (remote != null) baseline.edit().putString(key, remote).apply()
            continue
        }
        if (value != remote) write(key, value)
        if (before != next && scalar(field) == before) {
            source.edit().putInt(field, next).apply()
            changed = true
        }
        baseline.edit().putString(key, value).apply()
    }
    for ((key, prefs) in profiles) {
        val avatar = key.startsWith("avatar.")
        val before = initialProfiles[key]
        val previous = baseline.getString(key, null)
        val raw = read(key)
        val remote = if (raw == null) null else profileString(raw)?.takeIf { validProfile(it, avatar) } ?: continue
        if ((if (avatar) prefs.avatar else prefs.label) != before) {
            if (remote != null) baseline.edit().putString(key, remote).apply()
            continue
        }
        val value = if (before != null && (remote == null || previous != null && previous != before)) before
            else remote ?: continue
        if (value != remote) {
            if (!validProfile(value, avatar)) continue
            // Android quotes slashes too. Canonical base64 needs no escaping.
            write(key, if (avatar && value.startsWith("jpeg:")) "\"$value\"" else JSONObject.quote(value))
        }
        if (prefs.adoptProfile(avatar, before, value)) changed = true
        baseline.edit().putString(key, value).apply()
    }
    return changed
}

private fun validProfile(value: String, avatar: Boolean) = when {
    !avatar -> validAccountLabel(value)
    value.isEmpty() -> true
    value.startsWith("initials:") -> validInitials(value.removePrefix("initials:"))
    value.startsWith("jpeg:") -> decodeAccountPhoto(value.removePrefix("jpeg:"))?.let { it.recycle(); true } == true
    else -> false
}

private fun profileString(raw: String): String? = runCatching {
    require(raw.length in 2..32768 && raw.first() == '"' && raw.last() == '"')
    // Android JsonReader also accepts unknown backslash escapes. Reject
    // those explicitly so a malformed value cannot silently change a label.
    var index = 1
    while (index < raw.lastIndex) {
        if (raw[index++] == '\\') require(raw[index++] in "\\\"/bfnrtu")
    }
    JsonReader(StringReader("[$raw]")).use {
        it.beginArray()
        require(it.peek() == JsonToken.STRING)
        val value = it.nextString()
        it.endArray()
        require(it.peek() == JsonToken.END_DOCUMENT)
        value
    }
}.getOrNull()

private val folderDigest = Regex("[0-9a-f]{64}")
private fun decodeFolders(raw: String): Set<String>? = runCatching {
    val items = JSONArray(raw)
    require(items.length() <= 480)
    (0 until items.length()).mapTo(mutableSetOf()) { index ->
        items.getString(index).also { require(folderDigest.matches(it)) }
    }
}.getOrNull()
