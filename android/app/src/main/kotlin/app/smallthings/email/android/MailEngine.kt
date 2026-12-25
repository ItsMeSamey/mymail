package app.smallthings.email.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object MailEngine {
    init { System.loadLibrary("mail_client") }
    val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @JvmStatic external fun request(input: String): String
    @JvmStatic external fun finishRead(): Boolean
    @JvmStatic external fun credentials(): String
}

internal class MailModel(app: Application) : AndroidViewModel(app) {
    val page = MutableStateFlow(JSONObject())
    val busy = MutableStateFlow(false)
    val events = Channel<JSONObject>(Channel.UNLIMITED)
    val accounts = MutableStateFlow<List<String>>(emptyList())
    private val vault = Credentials(app)
    private var records = listOf<JSONObject>()
    private var active: JSONObject? = null
    private var polling = false
    var reading = false
    var filter = ""
    var searching = false
    val activeUser get() = active?.label("user").orEmpty()
    var draft: JSONObject? = null
    var download: ByteArray? = null
    var started = false

    fun start(link: String?) {
        if (started) return
        started = true
        viewModelScope.launch {
            busy.value = true
            runCatching { withContext(MailEngine.worker) {
                MailEngine.request("""{"action":"logout"}""")
                vault.accounts()
            } }
                .onSuccess { update(it) }
                .onFailure { error("Could not unlock saved accounts") }
            busy.value = false
            when {
                link != null -> send("mailto", path = link)
                records.isNotEmpty() -> signIn(0)
            }
        }
    }

    private fun update(items: List<JSONObject>) {
        records = items
        accounts.value = items.map { it.getString("user") + " · " + it.getString("host") }
    }

    fun signIn(index: Int) {
        val record = records[index]
        send(if (record.has("refresh")) "restore" else "connect", record)
    }

    fun forget(index: Int) {
        if (busy.value) return
        val remaining = records.filterIndexed { i, _ -> i != index }
        viewModelScope.launch {
            busy.value = true
            try {
                withContext(MailEngine.worker) { vault.save(remaining) }
                val removed = records[index] === active
                update(remaining)
                if (removed) {
                    withContext(MailEngine.worker) { MailEngine.request("""{"action":"logout"}""") }
                    active = null
                    reading = false
                    page.value = JSONObject()
                }
            } catch (_: Exception) { error("Could not forget account") }
            finally { busy.value = false }
        }
    }

    fun error(message: String) { events.trySend(JSONObject().put("error", message)) }
    fun stopPolling() { polling = false }
    fun outgoing() = active?.optJSONObject("smtp")

    fun send(action: String, id: Any? = null, path: String? = null, changes: JSONObject? = null) {
        if (busy.value) return
        busy.value = true
        val current = page.value
        val request = JSONObject().put("action", action).put("id", id).put("path", path)
            .put("folder", current.opt("folder")).put("changes", changes)
        if (action == "star" || action == "seen") {
            val row = current.getJSONArray("rows").getJSONObject(id as Int)
            request.put("key", row.getString("key")).put("enabled", !row.getBoolean(if (action == "star") "star" else "read"))
        }
        viewModelScope.launch {
            try {
                var reply = call(request)
                if (action == "batch" && changes?.has("next") == true && reply.has("rows")) {
                    page.value = reply
                    val next = minOf(changes.getInt("next"), reply.getJSONArray("rows").length() - 1)
                    if (next >= 0) reply = call(JSONObject().put("action","read").put("id",next).put("folder",reply.getInt("folder")))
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
                    if (action in listOf("star", "seen")) {
                        for (key in listOf("body", "rich", "files", "reply", "replyFields")) reply.put(key, current.opt(key))
                    }
                    reading = action == "read" || (reading && action == "star") || (action == "batch" && !reply.isNull("selected"))
                    if (action in listOf("folder", "connect", "restore", "oauth", "maildir")) filter = ""
                    page.value = reply
                    if (reply.optBoolean("previews")) warm(reply)
                    if (reading && action != "star") launch(MailEngine.worker) {
                        if (!MailEngine.finishRead()) error("Could not mark message as read")
                    }
                    if (action in listOf("restore", "oauth", "connect")) {
                        val login = if (action == "connect") id as JSONObject else withContext(MailEngine.worker) {
                            MailEngine.credentials().takeIf(String::isNotEmpty)?.let(::JSONObject)
                        }
                        active = login
                        if (login != null) {
                            val items = listOf(login) + records.filterNot {
                                it === id || (it.optString("user") == login.optString("user") && it.optString("host") == login.optString("host"))
                            }
                            withContext(MailEngine.worker) { vault.save(items) }
                            update(items)
                        }
                    } else if (action == "maildir") active = null
                } else {
                    events.send(reply)
                    if (action == "submit" && active?.has("refresh") == true) {
                        val saved = active
                        val updated = withContext(MailEngine.worker) {
                            MailEngine.credentials().takeIf(String::isNotEmpty)?.let(::JSONObject)
                        }
                        if (updated != null && updated.optString("refresh") != saved?.optString("refresh")) {
                            val items = records.map { if (it === saved) updated else it }
                            active = updated
                            update(items)
                            try {
                                withContext(MailEngine.worker) { vault.save(items) }
                            } catch (_: Exception) { error("Could not save renewed sign-in") }
                        }
                    }
                }
            } catch (_: Exception) { error("Mail operation failed") }
            finally { busy.value = false }
        }
    }

    private fun warm(current: JSONObject) = viewModelScope.launch {
        delay(220)
        if (busy.value || page.value !== current) return@launch
        val warmed = call(JSONObject().put("action", "warm"))
        if (!busy.value && page.value === current && warmed.optBoolean("warmed")) page.value = warmed
    }

    private suspend fun call(input: JSONObject) = withContext(MailEngine.worker) {
        JSONObject(MailEngine.request(input.toString()))
    }
}
