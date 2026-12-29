package app.smallthingz.bettermail

import android.content.Context

internal const val SETTINGS_RESOURCE = "account-only-v1:bettermail-settings"

internal fun syncMailPreferences(
    context: Context, account: String, owners: List<Pair<String, String>>,
    read: (String) -> String?, write: (String, String) -> Unit
): Boolean {
    val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    val intervals = context.getSharedPreferences("mail.preferences", Context.MODE_PRIVATE)
    val baseline = context.getSharedPreferences("mail.sync.$account", Context.MODE_PRIVATE)
    var changed = false
    val keys = mutableMapOf("theme" to "theme", "textSize" to "font", "names" to "names")
    for ((host, user) in owners) {
        val id = MailAccountPreferences(context, host, user).id
        keys["refresh.$id"] = "$id.refresh"
    }
    for ((key, field) in keys) {
        val source = if (key.startsWith("refresh.")) intervals else appearance
        fun current() = if (!source.contains(field)) null else source.getInt(field, 0)
        fun encode(value: Int) = if (key == "names") (value == 1).toString() else value.toString()
        fun decode(raw: String): Int? = when (key) {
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
