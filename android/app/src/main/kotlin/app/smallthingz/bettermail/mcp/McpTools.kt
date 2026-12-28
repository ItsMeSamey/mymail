package app.smallthingz.bettermail.mcp

import android.content.Context
import android.text.Html
import app.smallthingz.bettermail.*
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpInputs
import app.smallthingz.mcp.provider.McpTool
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

internal object McpTools {
    private const val VERSION = "2" // No inherited broad/handwritten grants.
    private fun invalid(): Nothing = throw McpTool.InvalidArguments()
    private fun resources(context: Context) = McpAccountDirectory.resources(context)

    private fun granted(context: Context, call: McpCall): List<McpAccountResource> =
        McpAccountScopes.selected(resources(context), McpAccountResource::id, call::permitsResource)

    private fun account(context: Context, call: McpCall, id: String): McpAccountResource {
        call.requireResource(id)
        val match = resources(context).singleOrNull { it.id == id } ?: invalid()
        call.requireResource(id)
        return match
    }

    private fun result(value: JSONObject) = McpTool.result(value.toString(), value)
    private fun inputs() = McpInputs.none().string("account_id", "Approved account ID from accounts.list.")

    private fun uiAccount(context: Context, activity: MainActivity, call: McpCall,
                          id: String): McpAccountResource {
        val account = account(context, call, id)
        val model = activity.model
        check(!activity.inPage && activity.hasWindowFocus() && !model.busy.value && activity.editor == null &&
            model.activeHost == account.host && model.activeUser == account.email)
        call.requireAccess()
        call.requireResource(id)
        return account
    }

    fun registered(context: Context): List<McpTool> = buildList {
        add(McpTool.action("accounts.list", "List only the mail accounts approved for this connection.",
            VERSION, McpInputs.none()) { call, _ ->
            val accounts = granted(context, call)
            val value = JSONObject().put("accounts", JSONArray(accounts.map {
                JSONObject().put("account_id", it.id).put("email", it.email)
            }))
            // Do not return even metadata if an enrolled resource retired after enumeration.
            accounts.forEach { call.requireResource(it.id) }
            result(value)
        })
        add(McpTool.action("settings.get", "Read BetterMail's display preferences (not account credentials).",
            VERSION, McpInputs.none()) { call, _ ->
            val accounts = granted(context, call)
            check(accounts.isNotEmpty())
            val value = with(context.mailSettings) {
                JSONObject().put("previewLines", previewLines).put("senderAboveSubject", senderAboveSubject)
                    .put("contactPicture", true).put("swipe", swipe).put("fontPercent", fontPercent)
            }
            accounts.forEach { call.requireResource(it.id) }
            result(value)
        })
        add(cachedTool(context, "folders.list", "List cached folders of an approved account.", "account_id"))
        add(cachedTool(context, "messages.search", "Search cached message summaries of an approved account and folder.",
            "account_id folder_id query? page? offset? limit?"))
        add(cachedTool(context, "messages.read", "Read cached message body and attachment metadata for an approved account.",
            "account_id folder_id message_id page? body_offset? body_limit?"))
        add(cachedTool(context, "attachments.read", "Read one bounded cached attachment chunk for an approved account.",
            "account_id folder_id message_id attachment_id page? offset?"))
        add(McpTool.ui("navigation.open", "Open an existing visible cached message in an approved account.",
            VERSION, inputs().string("folder_id", "Folder ID.").string("message_id", "Message ID."),
            MainActivity::class.java) { ui, call, args ->
            val id = args.string("account_id")
            uiAccount(context, ui, call, id)
            val model = ui.model
            val page = model.page.value
            check(page.getJSONArray("folders").getJSONObject(page.getInt("folder")).getString("key") == args.string("folder_id"))
            val row = page.getJSONArray("rows").objects().single { it.getString("key") == args.string("message_id") }
            call.requireResource(id)
            model.send("read", row.getInt("id"))
            call.requireResource(id)
            result(JSONObject().put("requested", true))
        })
        add(McpTool.ui("drafts.create", "Open a draft for an approved account. This never sends mail.",
            VERSION, inputs().string("to", "Recipient (empty for none).")
                .string("subject", "Subject (empty for none).").string("body", "Body (empty for none)."),
            MainActivity::class.java) { ui, call, args ->
            val id = args.string("account_id")
            uiAccount(context, ui, call, id)
            call.requireResource(id)
            ui.editor = Composer(ui, JSONObject().put("to", args.string("to"))
                .put("subject", args.string("subject")).put("body", args.string("body")))
            call.requireResource(id)
            result(JSONObject().put("requested", true))
        })
        add(McpTool.ui("accounts.sync", "Request refresh in an approved, foreground account.",
            VERSION, inputs(), MainActivity::class.java) { ui, call, args ->
            val id = args.string("account_id")
            uiAccount(context, ui, call, id)
            call.requireResource(id)
            ui.model.send("refresh")
            call.requireResource(id)
            result(JSONObject().put("requested", true))
        })
    }

    /** MCP SDK custom descriptors support optional paging fields. Validate every field
     * before reading the account cache, rather than relying on JSON coercion. */
    private fun cachedTool(context: Context, name: String, scope: String, spec: String): McpTool {
        val fields = spec.split(" ").map { it.removeSuffix("?") to !it.endsWith("?") }
        val numbers = setOf("offset", "limit", "body_offset", "body_limit", "page", "attachment_id")
        val properties = JSONObject()
        fields.forEach { (field, _) ->
            val definition = JSONObject().put("type", if (field in numbers) "integer" else "string")
            if (field in numbers) definition.put("minimum", if (field in setOf("page","limit","body_limit")) 1 else 0)
                .put("maximum", when (field) { "page" -> 24; "limit" -> 5; "body_limit" -> 1100; else -> Int.MAX_VALUE })
            properties.put(field, definition)
        }
        val schema = JSONObject().put("type", "object").put("properties", properties)
            .put("required", JSONArray(fields.filter { it.second }.map { it.first }))
            .put("additionalProperties", false)
        val descriptor = JSONObject().put("name", name).put("description", scope).put("inputSchema", schema)
        return McpTool(descriptor, scope, VERSION) { call, args ->
            if (args.keys().asSequence().any { key -> fields.none { it.first == key } }) invalid()
            fields.forEach { (field, required) ->
                if (!args.has(field)) {
                    if (required) invalid()
                } else {
                    val raw = args.opt(field)
                    if (field in numbers) {
                        if (raw !is Number) invalid()
                        val n = runCatching { BigDecimal(raw.toString()).intValueExact() }.getOrNull() ?: invalid()
                        val max = when (field) { "page" -> 24; "limit" -> 5; "body_limit" -> 1100; else -> Int.MAX_VALUE }
                        val min = if (field in setOf("page","limit","body_limit")) 1 else 0
                        if (n !in min..max) invalid()
                        args.put(field, n)
                    } else if (raw !is String || (required && raw.isEmpty())) invalid()
                }
            }
            val id = args.getString("account_id")
            val account = account(context, call, id)
            call.requireAccess()
            call.requireResource(id)
            val value = try { cached(context, account, name, args) } finally { McpTools.call("logout") }
            call.requireResource(id)
            result(value)
        }
    }

    // Keep the snapshot on this Binder worker's thread-local Rust client.
    private fun call(action: String, id: Any? = null, extra: JSONObject = JSONObject()) =
        JSONObject(MailEngine.request(extra.put("action", action).put("id", id).toString()))

    private fun cached(context: Context, account: McpAccountResource, name: String, args: JSONObject): JSONObject {
        val identity = JSONObject().put("host", account.host).put("user", account.email)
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
