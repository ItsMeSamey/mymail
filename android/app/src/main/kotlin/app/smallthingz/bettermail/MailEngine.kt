package app.smallthingz.bettermail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object MailEngine {
    init { System.loadLibrary("mail_client") }
    val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @JvmStatic external fun request(input: String): String
    @JvmStatic external fun page(input: String, payloads: Array<ByteArray?>): String
    @JvmStatic external fun finishRead(): Boolean
    @JvmStatic external fun credentials(): String
}

internal class MailModel(app: Application) : AndroidViewModel(app) {
    val page = MutableStateFlow(JSONObject())
    val busy = MutableStateFlow(false)
    val events = Channel<JSONObject>(Channel.UNLIMITED)
    val accounts = MutableStateFlow<List<String>>(emptyList())
    private val vault = Credentials(app)
    private val directory = app.filesDir.absolutePath

    private fun identity(record: JSONObject) = JSONObject()
        .put("host", record.getString("host")).put("user", record.getString("user"))

    private suspend fun cache(record: JSONObject? = null) = call(JSONObject()
        .put("action", "cache").put("path", directory).put("id", record?.let(::identity) ?: false))
    private var records = listOf<JSONObject>()
    private var active: JSONObject? = null
    private var polling = false
    var reading = false
    var filter = ""
    var searching = false
    val activeHost get() = active?.label("host").orEmpty()
    val activeOAuth get() = active?.has("refresh") == true
    val activeUser get() = active?.label("user").orEmpty()
    var draft: JSONObject? = null

    val localDraftBusy = MutableStateFlow(false)

    fun ownsLocalDraft(owner: JSONObject): Boolean {
        val active = page.value.optJSONObject("draftOwner") ?: return false
        return !page.value.optBoolean("unified") && active.optString("host") == owner.optString("host") &&
            active.optString("user") == owner.optString("user") && owner.optString("host").isNotEmpty()
    }

    suspend fun localDraftRequest(action: String, owner: JSONObject, receipt: JSONObject? = null,
                                  fields: JSONObject? = null): JSONObject {
        check(ownsLocalDraft(owner)) { "Draft account changed" }
        val request = JSONObject().put("action", action).put("owner", owner)
        receipt?.let { request.put("id", it.getString("id")).put("revision", it.getLong("revision")) }
        fields?.let {
            request.put("changes", it)
            if (action == "draft-save" && receipt == null)
                request.put("createToken", it.getString("localCreateToken"))
        }
        val result = call(request)
        check(ownsLocalDraft(owner)) { "Draft account changed" }
        check(!result.has("error")) { result.optString("error", "Local drafts unavailable") }
        when (action) {
            "draft-list" -> check(result.optJSONArray("drafts") != null)
            "draft-read" -> {
                val opened = result.getJSONObject("draft")
                check(opened.getString("id") == receipt?.getString("id") && opened.getLong("revision") > 0)
                check(result.optJSONObject("editor") != null)
            }
            "draft-save" -> {
                val saved = result.getJSONObject("draft")
                val revision = saved.getLong("revision")
                val old = receipt?.getLong("revision")
                check(saved.getString("id").isNotEmpty() &&
                    (receipt == null && revision == 1L ||
                     receipt != null && saved.getString("id") == receipt.getString("id") &&
                     (result.optBoolean("unchanged") && revision == old ||
                      !result.optBoolean("unchanged") && old != null && old < Long.MAX_VALUE && revision == old + 1)))
                check(result.optString("durability") in listOf("synced","platform-limited"))
                if (fields?.optBoolean("uncertain") == true) check(saved.optBoolean("uncertain"))
            }
            "draft-delete" -> check(result.optBoolean("deleted"))
        }
        return result
    }

    fun runLocalDraft(action: String, owner: JSONObject, receipt: JSONObject? = null,
                      fields: JSONObject? = null, done: (Result<JSONObject>) -> Unit): Boolean {
        if (localDraftBusy.value || !ownsLocalDraft(owner)) return false
        localDraftBusy.value = true
        viewModelScope.launch {
            val result = try {
                Result.success(localDraftRequest(action, owner, receipt, fields))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally { localDraftBusy.value = false }
            done(result)
        }
        return true
    }

    // Survives activity recreation. Only the exact retained composer snapshot
    // receives the revision; no new editor or account can adopt a late result.
    fun persistLocalDraftOnStop(owner: JSONObject, snapshot: JSONObject) {
        if (busy.value || localDraftBusy.value || !ownsLocalDraft(owner)) return
        val old = snapshot.optJSONObject("localDraft")
        draft = snapshot
        runLocalDraft("draft-save", owner, old, snapshot) { result ->
            if (draft === snapshot) {
                result.onSuccess { snapshot.put("localDraft", it.getJSONObject("draft")).put("localSaveUncertain", false) }
                    .onFailure {
                        if (old == null) snapshot.put("localSaveUncertain", true)
                        events.trySend(JSONObject().put("error", if (old == null)
                            "Local draft save unconfirmed. Reopen Local drafts before discarding." else "Local draft could not be saved"))
                    }
            }
        }
    }
    var downloads = emptyList<JSONObject>()

    suspend fun attachment(part: JSONObject): ByteArray = withContext(MailEngine.worker) {
        val id = part.getLong("id")
        val request = JSONObject().put("action", "attachment").put("id", id)
        val payloads = arrayOfNulls<ByteArray>(3)
        val reply = JSONObject(MailEngine.page(request.toString(), payloads))
        check(reply.getLong("id") == id)
        val data = payloads[2] ?: reply.getString("data").toByteArray()
        android.util.Base64.decode(data, android.util.Base64.DEFAULT).also {
            check(it.size.toLong() == part.getLong("size"))
        }
    }
    var route = ""
    var started = false

    private val preference = app.getSharedPreferences("navigation", 0)
    private var fromUnified = false

    private suspend fun merged(): JSONObject {
        val ids = org.json.JSONArray(records.map { if (it.has("pending")) JSONObject.NULL else identity(it) })
        return call(JSONObject().put("action", "unified").put("id", ids).put("path", directory))
            .also { check(it.optBoolean("unified")) }
    }

    fun unified() = showUnified(false)
    fun syncUnified() = showUnified(true)
    fun returnToUnified(): Boolean {
        if (!fromUnified) return false
        unified()
        return true
    }

    private fun showUnified(sync: Boolean) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                reading = false
                fromUnified = false
                active = null
                page.value = merged()
                preference.edit().putBoolean("unified", true).apply()
                if (sync) for (record in records) {
                    if (record.has("pending")) continue
                    cache(record)
                    val result = call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                        .put("id", record))
                    if (result.optBoolean("live")) {
                        active = record
                        renewCredentials()
                        active = null
                        call(JSONObject().put("action", "warm"))
                        page.value = merged()
                    } else error(result.label("error").ifEmpty { "Could not sync account" })
                }
            } catch (_: Exception) { error("Could not load unified inbox") }
            finally { busy.value = false }
        }
    }

    fun finishUnifiedCompose() {
        viewModelScope.launch {
            busy.first { !it }
            if (draft == null && preference.getBoolean("unified", false)) unified()
        }
    }

    fun composeFrom(index: Int) {
        val record = records.getOrNull(index) ?: return
        if (record.has("pending")) return signIn(index)
        send("cache", record, changes = JSONObject().put("compose", true))
    }

    fun start(link: String?) {
        if (started) return
        started = true
        viewModelScope.launch {
            busy.value = true
            runCatching { withContext(MailEngine.worker) { vault.accounts().let { accounts ->
                val hint = getApplication<Application>().noBackupFilesDir.resolve("pending-microsoft")
                if (!hint.isFile || hint.length() > 320) return@let accounts
                val address = hint.readText().trim()
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) return@let accounts
                val updated = if (accounts.any { it.label("user").equals(address, true) }) accounts else
                    accounts + JSONObject().put("user", address).put("host", "outlook.office365.com").put("pending", "microsoft")
                vault.save(updated)
                hint.delete()
                updated
            } } }
                .onSuccess { update(it) }
                .onFailure { error("Could not unlock saved accounts") }
            val ready = records.indexOfFirst { !it.has("pending") }
            if (ready < 0 || link != null) cache()
            busy.value = false
            when {
                link != null -> send("mailto", path = link)
                ready >= 0 && preference.getBoolean("unified", false) -> unified()
                ready >= 0 -> signIn(ready)
            }
        }
    }

    private fun update(items: List<JSONObject>) {
        records = items
        accounts.value = items.map { it.getString("user") + " · " + if (it.has("pending")) "Sign in" else it.getString("host") }
    }

    fun signIn(index: Int) {
        val item = records.getOrNull(index) ?: return
        if (item.has("pending")) send("oauth", identity(item).put("provider", item.getString("pending")))
        else send("cache", item)
    }

    fun forget(index: Int) {
        if (busy.value) return
        val record = records.getOrNull(index) ?: return
        val remaining = records.filterIndexed { i, _ -> i != index }
        viewModelScope.launch {
            busy.value = true
            try {
                withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val grants = app.smallthingz.bettermail.mcp.Pairing
                    grants.revokeAccount(context, app.smallthingz.bettermail.mcp.McpTools.accountId(record))
                }
                val result = call(JSONObject().put("action", "forget-cache").put("id", identity(record)))
                check(!result.has("error"))
                if (record === active) {
                    active = null
                    reading = false
                    page.value = JSONObject()
                }
                withContext(MailEngine.worker) { vault.save(remaining) }
                update(remaining)
                if (page.value.optBoolean("unified")) page.value = merged()
            } catch (_: Exception) { error("Could not forget account") }
            finally { busy.value = false }
        }
    }

    fun error(message: String) { events.trySend(JSONObject().put("error", message)) }
    fun stopPolling() { polling = false }
    var settingsIndex = -1
    class AccountSettings(val user: String, val host: String, val automatic: Boolean, val pending: Boolean, val outgoing: JSONObject?)
    fun settingsAccount() = records.getOrNull(settingsIndex)?.let {
        AccountSettings(it.getString("user"), it.getString("host"), it.has("refresh"), it.has("pending"), it.optJSONObject("smtp"))
    }
    fun saveOutgoing(settings: JSONObject) {
        val current = records.getOrNull(settingsIndex) ?: return
        if (busy.value || current.has("refresh") || current.has("pending")) return
        val updated = JSONObject(current.toString()).put("smtp", settings)
        viewModelScope.launch {
            busy.value = true
            try {
                val next = records.map { if (it === current) updated else it }
                withContext(MailEngine.worker) { vault.save(next) }
                if (active === current) active = updated
                update(next)
            } catch (_: Exception) { error("Could not save outgoing server") }
            finally { busy.value = false }
        }
    }
    fun outgoing() = active?.optJSONObject("smtp")

    fun send(action: String, id: Any? = null, path: String? = null, changes: JSONObject? = null) {
        if (busy.value) return
        val current = page.value
        val unifiedCompose = current.optBoolean("unified") && action == "cache" && changes?.optBoolean("compose") == true
        val request = JSONObject().put("action", action).put("id", id).put("path", path)
            .put("folder", current.opt("folder")).put("changes", changes)
        if (action in listOf("read", "star", "seen")) {
            val row = current.optJSONArray("rows")?.optJSONObject(id as? Int ?: -1)
            if (row == null || row.isNull("key")) return error("Message changed. Refresh the mailbox.")
            request.put("key", row.getString("key"))
            if (action != "read") request.put("enabled", !row.optBoolean(if (action == "star") "star" else "read"))
        }
        busy.value = true
        viewModelScope.launch {
            try {
                val routed = current.optBoolean("unified") && action in listOf("read", "seen", "star")
                if (routed) {
                    val row = current.getJSONArray("rows").getJSONObject(id as Int)
                    val source = records[row.getInt("accountIndex")]
                    val snapshot = call(JSONObject().put("action", "cache").put("path", directory)
                        .put("id", identity(source)).put("changes", JSONObject().put("inbox", true)))
                    val index = row.getInt("sourceId")
                    check(snapshot.getInt("folder") == row.getInt("folder") &&
                        snapshot.getJSONArray("rows").getJSONObject(index).getString("key") == row.getString("key"))
                    active = source
                    request.put("folder", row.getInt("folder")).put("id", index)
                }
                val offline = routed || current.optBoolean("cached")
                var reply = when {
                    action == "cache" -> {
                        val record = id as JSONObject
                        val snapshot = cache(record)
                        if (snapshot.has("rows") || snapshot.has("error")) snapshot else {
                            // Opening another account has already detached the previous transport.
                            reading = false
                            active = if (snapshot.optJSONObject("draftOwner") != null) record else null
                            // This is explicitly an owner-only local state,
                            // not a successful mailbox. Preserve it if IMAP
                            // reconnect fails so durable drafts stay usable.
                            page.value = snapshot
                            call(JSONObject().put("action", if (record.has("refresh")) "restore" else "connect")
                                .put("id", record))
                        }
                    }
                    offline && action == "submit" -> {
                        val online = resume(null)
                        if (online.optBoolean("live")) {
                            reading = false
                            page.value = online
                            call(request)
                        } else online
                    }
                    offline && action in listOf("refresh", "seen", "star", "batch") -> resume(request)
                    offline && action in listOf("read", "folder", "older", "newer") -> {
                        val local = call(request)
                        if (local.label("error") == "Not cached. Refresh to reconnect.") resume(request) else local
                    }
                    else -> call(request)
                }
                if (routed && (action != "read" || !reply.has("rows"))) {
                    active = null
                    if (reply.has("rows")) page.value = merged() else events.send(reply)
                    return@launch
                }
                if (action == "batch" && changes?.has("next") == true && reply.has("rows")) {
                    page.value = reply
                    val next = minOf(changes.getInt("next"), reply.getJSONArray("rows").length() - 1)
                    if (next >= 0) reply = call(JSONObject().put("action", "read").put("id", next)
                        .put("key", reply.getJSONArray("rows").getJSONObject(next).getString("key"))
                        .put("folder", reply.getInt("folder")))
                }
                if (reply.has("authorize")) {
                    polling = true
                    events.send(reply)
                    do {
                        delay(450)
                        reply = call(JSONObject().put("action", if (polling) "oauth-poll" else "oauth-cancel"))
                    } while (reply.optBoolean("waiting"))
                    polling = false
                }
                if (reply.has("rows")) {
                    if (routed) fromUnified = true
                    if (reading && action == "star" && current.optInt("selected", -1) == id) {
                        for (key in listOf("body", "rich", "headers", "files", "original", "reply", "replyFields", "replyAllFields")) reply.put(key, current.opt(key))
                    }
                    reading = action == "read" || (reading && action == "star") || (action == "batch" && !reply.isNull("selected"))
                    if (action in listOf("folder", "cache", "connect", "oauth", "maildir")) filter = ""
                    if (action in listOf("cache", "oauth", "connect")) {
                        val record = id as JSONObject
                        fromUnified = false
                        if (!unifiedCompose) preference.edit().putBoolean("unified", false).apply()
                        val login = when {
                            action == "oauth" -> credentials()
                            action == "cache" && record.has("refresh") && reply.optBoolean("live") -> credentials() ?: record
                            else -> record
                        }
                        active = login
                        if (login != null && records.firstOrNull() !== login && (!unifiedCompose || login !== record)) {
                            save(listOf(login) + records.filterNot {
                                it === id || (it.optString("user") == login.optString("user") && it.optString("host") == login.optString("host"))
                            })
                        }
                    } else if (action == "maildir") active = null
                    if (reply.optBoolean("cached") && active?.has("refresh") == true) reply.put("signedIn", activeUser)
                    page.value = reply
                    if (action == "cache" && changes?.optBoolean("compose") == true)
                        events.send(JSONObject().put("editor", JSONObject().put("returnUnified", unifiedCompose)))
                    if (reply.optBoolean("previews")) warm(reply)
                    if (reading && action != "star") {
                        if (reply.optBoolean("live")) finishRead()
                        else if (action == "read" && !reply.getJSONArray("rows").getJSONObject(reply.getInt("selected")).optBoolean("read")) {
                            syncRead(reply, request)
                        }
                    }
                } else {
                    events.send(reply)
                    if (action == "submit" && page.value.optBoolean("live")) renewCredentials()
                }
            } catch (_: Exception) {
                error(if (action == "submit") "Delivery uncertain. Check Sent before resending." else "Mail operation failed")
            }
            finally { busy.value = false }
        }
    }

    private fun finishRead() = viewModelScope.launch(MailEngine.worker) {
        if (!MailEngine.finishRead()) error("Could not mark message as read")
    }

    // Paint disk hits first. Revalidate the original key on the server only for unread mail.
    private fun syncRead(snapshot: JSONObject, request: JSONObject) = viewModelScope.launch {
        delay(350)
        if (page.value !== snapshot || busy.value) return@launch
        busy.value = true
        try {
            val online = resume(request)
            if (online.optBoolean("live") && page.value === snapshot) {
                page.value = online
                finishRead()
            } else error(online.label("error").ifBlank { "Could not mark message as read" })
        } catch (_: Exception) { error("Could not mark message as read") }
        finally { busy.value = false }
    }

    private suspend fun resume(changes: JSONObject?): JSONObject {
        val record = checkNotNull(active)
        val reply = call(JSONObject().put("action", "resume").put("id", record).put("changes", changes))
        if (reply.optBoolean("live")) renewCredentials()
        return reply
    }

    private suspend fun credentials() = withContext(MailEngine.worker) {
        MailEngine.credentials().takeIf(String::isNotEmpty)?.let(::JSONObject)
    }

    private suspend fun renewCredentials() {
        val old = active ?: return
        if (!old.has("refresh")) return
        val login = credentials() ?: return
        if (login.optString("refresh") == old.optString("refresh")) return
        active = login
        save(records.map { if (it === old) login else it })
    }

    private suspend fun save(items: List<JSONObject>) {
        update(items)
        try { withContext(MailEngine.worker) { vault.save(items) } }
        catch (_: Exception) { error("Could not save sign-in") }
    }

    private fun warm(current: JSONObject) = viewModelScope.launch {
        delay(220)
        if (busy.value || page.value !== current) return@launch
        val warmed = call(JSONObject().put("action", "warm"))
        if (!busy.value && page.value === current && warmed.optBoolean("warmed")) page.value = warmed
    }

    private suspend fun call(input: JSONObject) = withContext(MailEngine.worker) {
        if (input.optString("action") == "cache") input.put("dataAnchor", directory).put("dataPath", directory)
        val payloads = arrayOfNulls<ByteArray>(3)
        JSONObject(MailEngine.page(input.toString(), payloads)).apply {
            payloads[0]?.let { put("body", it.decodeToString()) }
            payloads[1]?.let { put("rich", it.decodeToString()) }
            payloads[2]?.let { put("data", it.decodeToString()) }
        }
    }
}
