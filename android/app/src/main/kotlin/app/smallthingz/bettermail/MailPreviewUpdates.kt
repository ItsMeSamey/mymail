package app.smallthingz.bettermail

import org.json.JSONArray
import org.json.JSONObject

// A background reply owns no navigation, selection, flags or row order. Match
// the immutable envelope before publishing a new snapshot of the visible rows.
internal fun fillMailPreviews(page: JSONObject, owner: Pair<String, String>, reply: JSONObject): JSONObject {
    if (reply.has("error") || page.has("error") || !page.isNull("selected")) return page
    val warm = reply.opt("warmed") == true
    val rows = page.optJSONArray("rows") ?: return page
    val patches = reply.optJSONArray(if (warm) "rows" else "previewRows") ?: return page
    if (patches.length() == 0) return page
    val folder = if (warm) {
        if (UnifiedMailboxRoute.owner(reply.optJSONObject("draftOwner")) != owner) return page
        UnifiedMailboxRoute.folderKey(reply)
    } else reply.opt("previewFolder") as? String
    if (folder.isNullOrBlank()) return page
    val source = if (page.opt("unified") == true) {
        val entry = UnifiedMailboxRoute.source(page, owner) ?: return page
        if (entry.folderKey != folder) return page
        entry
    } else {
        if (UnifiedMailboxRoute.owner(page.optJSONObject("draftOwner")) != owner ||
            page.has("owner") && UnifiedMailboxRoute.snapshotOwner(page) != owner ||
            UnifiedMailboxRoute.folderKey(page) != folder) return page
        null
    }
    val byKey = HashMap<String, JSONObject>()
    for (i in 0 until patches.length()) {
        val patch = patches.optJSONObject(i) ?: continue
        val key = patch.opt("key") as? String ?: continue
        if (key.startsWith("imap:") && byKey.put(key, patch) != null) return page
    }
    fun copy(value: JSONObject) = JSONObject().apply {
        value.keys().forEach { key -> put(key, value.get(key)) }
    }
    var changed: JSONArray? = null
    val matched = HashSet<String>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (source != null && (row.opt("accountIndex") != source.index ||
                row.opt("folder") != source.value.opt("folder"))) continue
        val key = row.opt("key") as? String ?: continue
        val patch = byKey[key] ?: continue
        if (!matched.add(key)) return page
        val bytes = row.opt("bytes")
        if ((bytes !is Int && bytes !is Long) || bytes != patch.opt(if (warm) "bytes" else "size") ||
            !row.has("mid") || !patch.has("mid") || row.opt("mid") != patch.opt("mid")) continue
        val subject = row.label("subject").trim()
        val old = row.label("preview").trim()
        if (old.isNotEmpty() && old != subject) continue
        val text = (patch.opt("preview") as? String)?.trim() ?: continue
        if (text.isEmpty() || text == subject) continue
        if (changed == null) changed = JSONArray().apply {
            for (index in 0 until rows.length()) put(rows.get(index))
        }
        changed.put(i, copy(row).put("preview", text))
    }
    return if (changed == null) page else copy(page).put("rows", changed).put("warmed", true)
}
