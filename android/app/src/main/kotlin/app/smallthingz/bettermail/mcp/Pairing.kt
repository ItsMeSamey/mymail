package app.smallthingz.bettermail.mcp

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal data class Grant(val packageName: String, val label: String, val account: String, val revision: Long, val key: String)
internal class Ticket(val caller: AndroidCallerIdentity, val revision: Long, val expires: Long)

internal object Pairing {
    private val tickets = mutableMapOf<String, Ticket>()
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "mcp-v2"))
    private fun read(context: Context): JSONObject {
        val file = file(context)
        return try { JSONObject(String(file.readFully(), Charsets.UTF_8)) } catch (_: java.io.FileNotFoundException) { JSONObject() }
    }

    private fun save(context: Context, data: JSONObject) {
        val file = file(context)
        val out = file.startWrite()
        try {
            out.write(data.toString().toByteArray())
            file.finishWrite(out)
            check(read(context).toString() == data.toString())
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun JSONObject.grant(key: String): Grant? {
        val row = optJSONObject(key) ?: return null
        val approved = row.optLong("approved")
        if (approved <= row.optLong("revoked")) return null
        return Grant(row.getString("package"), row.getString("label"), row.getString("account"), approved, key)
    }

    @Synchronized fun grants(context: Context): List<Grant> =
        read(context).run { keys().asSequence().mapNotNull { grant(it) }.toList() }

    @Synchronized fun current(context: Context, grant: Grant): Boolean =
        read(context).grant(grant.key) == grant &&
            AndroidCallerIdentityResolver(context).resolve(grant.key.substringBefore(':').toInt())?.key == grant.key

    @Synchronized fun revokeAccount(context: Context, account: String) {
        // A picker may still show the removed account. Its approval must not outlive removal.
        tickets.clear()
        grants(context).filter { it.account == account }.forEach { check(revoke(context, it)) }
    }

    @Synchronized fun revoke(context: Context, grant: Grant): Boolean {
        val data = read(context)
        if (data.grant(grant.key) != grant) return false
        val row = data.getJSONObject(grant.key)
        row.put("revoked", row.getLong("issued")).remove("account")
        tickets.entries.removeAll { it.value.caller.key == grant.key }
        save(context, data)
        return true
    }

    @Synchronized fun state(context: Context, caller: AndroidCallerIdentity, cutoff: Long?): String? {
        val data = read(context)
        val row = data.optJSONObject(caller.key) ?: JSONObject()
        val issued = row.optLong("issued")
        if (cutoff != null) {
            if (cutoff !in 0..issued) return null
            if (cutoff > row.optLong("revoked")) {
                row.put("revoked", cutoff)
                if (row.optLong("approved") <= cutoff) row.remove("account")
                tickets.entries.removeAll { it.value.caller.key == caller.key && it.value.revision <= cutoff }
                save(context, data)
            }
        }
        return JSONObject().put("revision", issued.toString()).put("revoked_through", row.optLong("revoked").toString())
            .put("granted", data.grant(caller.key) != null).toString()
    }

    @Synchronized fun request(context: Context, caller: AndroidCallerIdentity): PendingIntent? {
        val now = SystemClock.elapsedRealtime()
        tickets.entries.removeAll { it.value.expires <= now || it.value.caller.key == caller.key }
        if (tickets.size >= 32) return null
        val data = read(context)
        val row = data.optJSONObject(caller.key) ?: JSONObject()
        val revision = Math.addExact(row.optLong("issued"), 1L)
        save(context, data.put(caller.key, row.put("issued", revision)))
        val nonce = UUID.randomUUID().toString()
        tickets[nonce] = Ticket(caller, revision, now + 120_000)
        val intent = Intent(context, PairActivity::class.java).setAction(nonce).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    }

    @Synchronized fun review(nonce: String) = tickets[nonce]?.takeIf { it.expires > SystemClock.elapsedRealtime() }
    @Synchronized fun deny(nonce: String) { tickets.remove(nonce) }

    @Synchronized fun approve(context: Context, nonce: String, account: String): Boolean {
        val ticket = review(nonce) ?: return false
        tickets.remove(nonce)
        val caller = ticket.caller
        if (!AndroidCallerIdentityResolver(context).isCurrent(caller)) return false
        val data = read(context)
        val row = data.getJSONObject(caller.key)
        if (row.getLong("issued") != ticket.revision || row.optLong("revoked") >= ticket.revision) return false
        row.put("approved", ticket.revision).put("package", caller.packageName)
            .put("label", caller.label).put("account", account)
        save(context, data)
        return true
    }
}
