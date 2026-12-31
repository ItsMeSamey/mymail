package app.smallthingz.bettermail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** No credentials, native handles or mutable account positions cross workers. */
internal class CachedMailNavigation(
    val owner: Pair<String, String>?,
    val folder: String? = null,
    val key: String? = null,
    val route: UnifiedMailboxRoute.Captured? = null,
    val fillMissing: Boolean = false,
    val number: Int = 1,
) {
    companion object {
        // JNI owns one client per thread. Never run these calls on a shared IO thread.
        val dispatcher by lazy { Executors.newSingleThreadExecutor().asCoroutineDispatcher() }

        fun reader(view: JSONObject, id: Int): CachedMailNavigation? {
            val row = view.optJSONArray("rows")?.optJSONObject(id) ?: return null
            if (view.optBoolean("unified")) {
                val route = UnifiedMailboxRoute.capture(view, listOf(row)) ?: return null
                return CachedMailNavigation(route.source.owner, route.source.folderKey, route.rows.single().key, route)
            }
            val owner = UnifiedMailboxRoute.owner(view.optJSONObject("draftOwner")) ?: return null
            val folder = UnifiedMailboxRoute.folderKey(view) ?: return null
            val key = row.opt("key") as? String ?: return null
            if (key.isEmpty() || position(view, key) != id) return null
            return CachedMailNavigation(owner, folder, key, number = view.optInt("number", 1))
        }

        private fun position(view: JSONObject, key: String): Int? {
            val rows = view.optJSONArray("rows") ?: return null
            val index = (0 until rows.length()).singleOrNull { rows.optJSONObject(it)?.opt("key") == key } ?: return null
            return index.takeIf { rows.optJSONObject(index)?.opt("id") == index }
        }

        suspend fun local(request: JSONObject): JSONObject {
            if (!MailEngine.available) return JSONObject()
            val action = request.optString("action")
            check(action in listOf("cache", "unified", "read", "cache-peek"))
            val payloads = arrayOfNulls<ByteArray>(3)
            val result = try {
                MailEngine.page(request.toString(), payloads)
            } finally {
                // Close the thread-local reader even when JNI fails or Back
                // cancels this job while the synchronous call is in progress.
                if (action == "read") MailEngine.request("""{"action":"logout"}""")
            }
            if (action != "read") return unpack(result, payloads)
            return afterRead(payloads) { unpack(result, payloads) }
        }

        // Only detached bytes can leave this thread. In particular, never
        // suspend between opening a cache and its corresponding native read.
        internal suspend inline fun <T> afterRead(payloads: Array<ByteArray?>, crossinline decode: () -> T): T {
            currentCoroutineContext().ensureActive()
            return if (payloads[0] == null && payloads[1] == null) decode()
                else withContext(Dispatchers.Default) { decode() }
        }

        private fun unpack(result: String, payloads: Array<ByteArray?>) =
            JSONObject(result).apply {
                payloads[0]?.let { put("body", it.decodeToString()) }
                payloads[1]?.let { put("rich", it.decodeToString()) }
                // Files and source handles belong exclusively to this thread's client.
                remove("original")
                remove("files")
                remove("responsive")
            }
    }

    private fun matches(view: JSONObject) = view.opt("cached") == true && view.opt("live") == false &&
        UnifiedMailboxRoute.snapshotOwner(view) == owner && view.optJSONArray("rows") != null &&
        (folder == null || UnifiedMailboxRoute.folderKey(view) == folder && view.optInt("number", 1) == number)

    suspend fun open(directory: String, accounts: JSONArray, read: Boolean,
                     call: suspend (JSONObject) -> JSONObject): JSONObject? {
        if (owner == null) {
            val selected = folder ?: UnifiedFolders.INBOX
            return call(UnifiedFolders.request(directory, accounts, selected)).takeIf { UnifiedFolders.matches(it, selected) }
        }
        val id = JSONObject().put("host", owner.first).put("user", owner.second)
        val snapshot = call(JSONObject().put("action", "cache").put("path", directory).put("id", id)
            .put("dataAnchor", directory).put("dataPath", directory).put("changes", JSONObject().put("folderKey", folder).put("number", number)))
        // A blocking cache lookup may have outlived its tap. Do not spend
        // the single JNI worker parsing a MIME body for a superseded reader.
        currentCoroutineContext().ensureActive()
        if (!matches(snapshot) || route != null && read && UnifiedMailboxRoute.remap(route, snapshot) == null) return null
        if (!read || key == null) return snapshot
        val index = position(snapshot, key) ?: return null
        return call(JSONObject().put("action", "read").put("id", index).put("key", key)
            .put("folder", snapshot.getInt("folder"))).takeIf {
            // An envelope without a payload must leave the live fallback queued.
            // An explicitly empty text part is valid, e.g. attachment-only mail.
            it.isNull("error") && (it.opt("body") is String || it.opt("rich") is String) &&
                matches(it) && it.opt("selected") == index && position(it, key) == index
        }
    }
}
