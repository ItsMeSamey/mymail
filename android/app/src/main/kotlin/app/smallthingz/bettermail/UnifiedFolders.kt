package app.smallthingz.bettermail

import org.json.JSONArray
import org.json.JSONObject

/** The unified key belongs to the drawer. Only the provider's exact folder key
 * may cross the cache boundary for a read, flag change, copy or move. */
internal object UnifiedFolders {
    const val INBOX = "inbox"

    fun digest(key: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(64) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(hex[value shr 4]).append(hex[value and 15])
            }
        }
    }

    fun inbox(folder: JSONObject) = folder.opt("unifiedFolder") == INBOX || folder.optString("key").equals(INBOX, true)

    fun visible(folder: JSONObject, hidden: Set<String>) = hidden.isEmpty() || inbox(folder) ||
        digest(folder.optString("key")) !in hidden

    fun current(view: JSONObject?) = view?.optString("unifiedFolder", INBOX) ?: INBOX

    fun request(directory: String, accounts: JSONArray, folder: String) = JSONObject()
        .put("action", "unified").put("id", accounts).put("path", directory).put("unifiedFolder", folder)

    fun matches(view: JSONObject, folder: String): Boolean = view.opt("unified") == true &&
        view.optJSONArray("rows") != null && current(view) == folder &&
        (!view.has("unifiedFolder") || UnifiedMailboxRoute.folderKey(view) == folder)

    fun choice(view: JSONObject, index: Int): String? {
        if (!matches(view, current(view))) return null
        return (view.optJSONArray("folders")?.optJSONObject(index)?.opt("key") as? String)
            ?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
    }

    /** Each server can have a different folder order, display name and path.
     * The Rust core resolves special-use flags and custom paths. */
    fun index(view: JSONObject, folder: String): Int? {
        val folders = view.optJSONArray("folders") ?: return null
        return (0 until folders.length()).singleOrNull { i ->
            folders.optJSONObject(i)?.opt("unifiedFolder") == folder
        }
    }

    fun missing(view: JSONObject): Set<Pair<String, String>> {
        val sources = view.optJSONArray("accountCounts") ?: return emptySet()
        return buildSet {
            for (i in 0 until sources.length()) {
                val source = sources.optJSONObject(i) ?: continue
                if (source.opt("cached") != false && source.opt("refreshRequired") != true) continue
                // A known account without this folder must not fall back to Inbox.
                if (source.optJSONArray("folders") != null && source.isNull("folder")) continue
                UnifiedMailboxRoute.owner(source.optJSONObject("owner"), canonical = true)?.let(::add)
            }
        }
    }
}
