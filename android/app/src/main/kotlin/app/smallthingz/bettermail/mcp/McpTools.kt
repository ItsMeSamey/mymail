package app.smallthingz.bettermail.mcp

import android.content.Context
import android.text.Html
import app.smallthingz.bettermail.*
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal object McpTools {
    var foreground = WeakReference<MainActivity>(null)
    fun accountId(record: JSONObject) = UUID.nameUUIDFromBytes(
        (record.getString("host") + "\u0000" + record.getString("user")).toByteArray()
    ).toString()

    private fun records(context: Context) = Credentials(context).accounts().filterNot { it.has("pending") }
    fun accounts(context: Context) = records(context).associate { accountId(it) to it.getString("user") }

    private val tools = mapOf(
        "accounts.list" to "",
        "folders.list" to "account_id",
        "messages.search" to "account_id folder_id query? page? offset? limit?",
        "messages.read" to "account_id folder_id message_id page? body_offset? body_limit?",
        "attachments.read" to "account_id folder_id message_id attachment_id page? offset?",
        "settings.get" to "",
        "navigation.open" to "account_id folder_id message_id",
        "drafts.create" to "account_id to? subject? body?",
        "accounts.sync" to "account_id"
    )
    private fun catalog() = JSONObject().put("tools", JSONArray(tools.map { (name, spec) ->
        val keys = spec.split(" ").filter { it.isNotEmpty() }
        val properties = JSONObject()
        for (key in keys) {
            val field = key.removeSuffix("?")
            val number = field in setOf("offset","limit","body_offset","body_limit","page","attachment_id")
            properties.put(field, JSONObject().put("type", if (number) "integer" else "string"))
        }
        JSONObject().put("name", name).put("inputSchema", JSONObject().put("type", "object")
            .put("properties", properties).put("required", JSONArray(keys.filterNot { it.endsWith("?") })))
    }))

    fun rpc(context: Context, grant: Grant, request: JSONObject): JSONObject {
        check(Pairing.current(context, grant))
        if (request.getString("method") == "tools/list") return catalog()
        val params = request.getJSONObject("params")
        val name = params.getString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        val record = records(context).single { accountId(it) == grant.account }
        require(name in tools && args.optString("account_id", grant.account) == grant.account)
        val result = when (name) {
            "accounts.list" -> JSONObject().put("accounts", JSONArray().put(JSONObject()
                .put("account_id", grant.account).put("email", record.getString("user"))))
            "settings.get" -> with(context.mailSettings) {
                JSONObject().put("previewLines", previewLines).put("senderAboveSubject", senderAboveSubject)
                    // Preserve the read-only MCP field: contact pictures are now always enabled.
                    .put("contactPicture", true).put("swipe", swipe).put("fontPercent", fontPercent)
            }
            "navigation.open", "drafts.create", "accounts.sync" -> runBlocking(Dispatchers.Main.immediate) {
                val ui = checkNotNull(foreground.get())
                val model = ui.model
                check(!ui.inPage && ui.hasWindowFocus() && !model.busy.value && ui.editor == null &&
                    model.activeHost == record.getString("host") && model.activeUser == record.getString("user"))
                check(Pairing.current(context, grant))
                when (name) {
                    "accounts.sync" -> model.send("refresh")
                    "drafts.create" -> ui.editor = Composer(ui, JSONObject().put("to", args.label("to"))
                        .put("subject", args.label("subject")).put("body", args.label("body")))
                    else -> {
                        val page = model.page.value
                        check(page.getJSONArray("folders").getJSONObject(page.getInt("folder")).getString("key") == args.getString("folder_id"))
                        val row = page.getJSONArray("rows").objects().single { it.getString("key") == args.getString("message_id") }
                        model.send("read", row.getInt("id"))
                    }
                }
                JSONObject().put("requested", true)
            }
            else -> try { cached(context, record, name, args) } finally { call("logout") }
        }
        check(Pairing.current(context, grant))
        return JSONObject().put("structuredContent", result).put("isError", false)
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", result.toString())))
    }

    // Keep the snapshot on this Binder worker's thread-local Rust client.
    private fun call(action: String, id: Any? = null, extra: JSONObject = JSONObject()) =
        JSONObject(MailEngine.request(extra.put("action", action).put("id", id).toString()))

    private fun cached(context: Context, record: JSONObject, name: String, args: JSONObject): JSONObject {
        val identity = JSONObject().put("host", record.getString("host")).put("user", record.getString("user"))
        val snapshot = call("cache", identity, JSONObject().put("path", context.filesDir.absolutePath))
        check(snapshot.optBoolean("cached"))
        val folders = snapshot.getJSONArray("folders").objects()
        if (name == "folders.list") return JSONObject().put("folders", JSONArray(folders.map {
            JSONObject().put("folder_id", it.getString("key")).put("name", it.getString("name"))
        }))
        val folder = folders.single { it.getString("key") == args.getString("folder_id") }.getInt("id")
        var page = call("folder", folder)
        val number = args.optInt("page", 1)
        require(number in 1..24)
        repeat(number - 1) { page = call("older") }
        check(page.getInt("folder") == folder && page.getInt("number") == number)
        val rows = page.getJSONArray("rows").objects()
        if (name == "messages.search") {
            val query = args.label("query")
            val found = rows.filter { row -> listOf("subject","sender","address","preview").any { row.label(it).contains(query, true) } }
            val offset = args.optInt("offset", 0)
            val batch = found.drop(offset).take(args.optInt("limit", 5).coerceIn(1, 5))
            return JSONObject().put("messages", JSONArray(batch.map {
                JSONObject().put("message_id", it.getString("key")).put("sender", it.label("sender").take(60))
                    .put("subject", it.label("subject").take(120)).put("read", it.optBoolean("read"))
            })).put("more", offset + batch.size < found.size).put("older", page.optBoolean("older"))
        }
        val row = rows.single { it.getString("key") == args.getString("message_id") }
        val message = call("read", row.getInt("id"), JSONObject().put("folder", folder).put("key", row.getString("key")))
        check(message.getInt("selected") == row.getInt("id"))
        val files = message.getJSONArray("files")
        if (name == "attachments.read") {
            val id = files.getJSONObject(args.getInt("attachment_id")).getLong("id")
            val data = call("attachment", id).getString("data")
            val offset = args.optInt("offset", 0)
            require(offset in 0..data.length && offset % 4 == 0)
            return JSONObject().put("base64", data.substring(offset, minOf(data.length, offset + 4096))).put("length", data.length)
        }
        val body = message.label("body").ifBlank { Html.fromHtml(message.label("rich"), Html.FROM_HTML_MODE_COMPACT).toString() }
        val start = args.optInt("body_offset", 0)
        val chunk = body.drop(start).take(args.optInt("body_limit", 1100).coerceIn(1, 1100))
        return JSONObject().put("body", chunk).put("length", body.length).put("attachments", JSONArray(files.objects().mapIndexed { index, file ->
            file.remove("id")
            file.put("attachment_id", index)
        }))
    }
}
