package app.smallthingz.bettermail

import android.content.Context
import org.json.JSONArray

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
    for ((host, user) in owners) {
        val id = MailAccountPreferences(context, host, user).id
        keys["refresh.$id"] = "$id.refresh"
        val key = "folders.$id"
        val field = "$id.hidden"
        fun current() = intervals.getStringSet(field, null)?.toSet()
        val local = current()
        val previous = baseline.getStringSet(key, null)
        val raw = read(key)
        val remote = if (raw == null) null else decodeFolders(raw) ?: continue
        val next = when {
            local == null -> remote
            remote == null -> local
            previous == null -> remote
            else -> (remote - (previous - local)) + (local - previous)
        } ?: continue
        if (next.size > 480 || current() != local) continue
        if (next != remote) write(key, JSONArray(next.sorted()).toString())
        if (next != local && current() == local) {
            intervals.edit().putStringSet(field, next).apply()
            changed = true
        }
        baseline.edit().putStringSet(key, next).apply()
    }
    for ((key, field) in keys) {
        val source = if (key.startsWith("refresh.")) intervals else appearance
        fun current() = if (!source.contains(field)) null else source.getInt(field, 0)
        fun encode(value: Int) = if (key == "names") (value == 1).toString() else value.toString()
        fun decode(raw: String): Int? = when (key) {
            "lines" -> raw.toIntOrNull()?.takeIf { it == 2 || it == 3 }
            "swipeLeft", "swipeRight", "pageOrder" -> raw.toIntOrNull()?.takeIf { it in 0..4 }
            "theme" -> raw.toIntOrNull()?.takeIf { it == -1 || it == 1 || it == 2 }
            "textSize" -> raw.toIntOrNull()?.takeIf { it in 80..160 }
            "names" -> raw.toBooleanStrictOrNull()?.let { if (it) 1 else 0 }
            else -> raw.toIntOrNull()?.takeIf { it in listOf(0, 1, 5, 15, 30, 60) }
        }
        val before = current()
        val local = before?.let(::encode)
        val previous = baseline.getString(key, null)
        val remote = read(key)
        if (remote != null && decode(remote) == null) continue
        val value = if (local != null && (remote == null || previous != null && previous != local)) local else remote
        val next = decode(value ?: continue) ?: continue
        if (current() != before) continue
        if (value != remote) write(key, value)
        if (before != next && current() == before) {
            source.edit().putInt(field, next).apply()
            changed = true
        }
        baseline.edit().putString(key, value).apply()
    }
    return changed
}

private val folderDigest = Regex("[0-9a-f]{64}")
private fun decodeFolders(raw: String): Set<String>? = runCatching {
    val items = JSONArray(raw)
    require(items.length() <= 480)
    (0 until items.length()).mapTo(mutableSetOf()) { index ->
        items.getString(index).also { require(folderDigest.matches(it)) }
    }
}.getOrNull()
