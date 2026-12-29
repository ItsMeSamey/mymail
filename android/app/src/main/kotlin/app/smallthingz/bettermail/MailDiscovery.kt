package app.smallthingz.bettermail

import android.net.DnsResolver
import android.os.Build
import android.os.CancellationSignal
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class MailSetup(val provider: String, val host: String, val smtp: String = "")

private val google = MailSetup("google", "imap.gmail.com", "smtp.gmail.com")
private val microsoft = MailSetup("microsoft", "outlook.office365.com", "smtp.office365.com")
private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")

private fun mailDomain(input: String): String? {
    val name = input.trim().removeSuffix(".")
    if (name.length !in 3..253 || '.' !in name || !name.split('.').all(label::matches)) return null
    return name.lowercase().takeIf { it.substringAfterLast('.').any { c -> c in 'a'..'z' } }
}

// Mailcraft provider presets. Password accounts currently support only implicit SMTP TLS (465).
internal fun discoverMail(domain: String): MailSetup? = when (mailDomain(domain)) {
    "gmail.com", "googlemail.com" -> google
    "outlook.com", "hotmail.com", "live.com", "msn.com", "outlook.co.uk", "hotmail.co.uk", "live.co.uk",
    "outlook.de", "hotmail.de", "live.de", "outlook.fr", "hotmail.fr", "live.fr", "hotmail.it", "live.it",
    "hotmail.es", "live.ca", "live.nl", "live.com.au", "outlook.com.au", "outlook.jp" -> microsoft
    "yahoo.com", "ymail.com", "rocketmail.com", "yahoo.co.uk", "yahoo.ca", "yahoo.com.au", "yahoo.de",
    "yahoo.fr", "yahoo.it", "yahoo.es", "yahoo.in", "yahoo.co.in", "yahoo.com.br" ->
        MailSetup("imap", "imap.mail.yahoo.com", "smtp.mail.yahoo.com")
    "fastmail.com", "fastmail.fm" -> MailSetup("imap", "imap.fastmail.com", "smtp.fastmail.com")
    "aol.com" -> MailSetup("imap", "imap.aol.com", "smtp.aol.com")
    "zoho.com", "zohomail.com" -> MailSetup("imap", "imap.zoho.com", "smtp.zoho.com")
    "icloud.com", "me.com", "mac.com" -> MailSetup("imap", "imap.mail.me.com")
    "gmx.com", "gmx.us" -> MailSetup("imap", "imap.gmx.com")
    "gmx.net", "gmx.de", "gmx.at", "gmx.ch" -> MailSetup("imap", "imap.gmx.net")
    "web.de" -> MailSetup("imap", "imap.web.de")
    "mail.com" -> MailSetup("imap", "imap.mail.com")
    else -> null
}

private const val MX = 15

private val dnsQueryRandom by lazy { SecureRandom() }

// DnsResolver's typed name overload is restricted to A/AAAA/HTTPS in
// the current SDK. The public raw-packet overload supports an MX question
// while retaining Android's network selection, DNS cache and cancellation.
internal fun mailMxQuery(domain: String, id: Int): ByteArray? {
    val name = mailDomain(domain) ?: return null
    require(id in 0..65535)
    return ByteBuffer.allocate(18 + name.length).apply {
        putShort(id.toShort())
        putShort(0x0100) // Standard query, recursion desired.
        putShort(1) // One question.
        putShort(0); putShort(0); putShort(0)
        for (part in name.split('.')) {
            put(part.length.toByte())
            put(part.toByteArray(Charsets.US_ASCII))
        }
        put(0)
        putShort(MX.toShort())
        putShort(1) // IN
    }.array()
}

internal suspend fun discoverHostedMail(domain: String): MailSetup? {
    val name = mailDomain(domain) ?: return null
    if (Build.VERSION.SDK_INT < 29 || discoverMail(name) != null) return null
    return withTimeoutOrNull(2500) {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { result ->
                val signal = CancellationSignal()
                result.invokeOnCancellation { signal.cancel() }
                val callback = object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        result.resume(if (rcode == 0) mailFromMx(name, answer) else null)
                    }
                    override fun onError(error: DnsResolver.DnsException) = result.resume(null)
                }
                try {
                    val query = checkNotNull(mailMxQuery(name, dnsQueryRandom.nextInt(65536)))
                    DnsResolver.getInstance().rawQuery(null, query,
                        DnsResolver.FLAG_EMPTY, Dispatchers.IO.asExecutor(), signal, callback)
                } catch (_: SecurityException) {
                    result.resume(null)
                } catch (_: IllegalArgumentException) {
                    result.resume(null)
                }
            }
        }
    }
}

private fun exchanger(host: String): MailSetup? = when {
    host == "smtp.google.com" || host == "aspmx.l.google.com" ||
        host in listOf("alt1.aspmx.l.google.com", "alt2.aspmx.l.google.com", "alt3.aspmx.l.google.com",
            "alt4.aspmx.l.google.com", "aspmx2.googlemail.com", "aspmx3.googlemail.com",
            "aspmx4.googlemail.com", "aspmx5.googlemail.com") -> google
    host.endsWith(".mail.protection.outlook.com") || host.endsWith(".olc.protection.outlook.com") ||
        host.endsWith(".mx.microsoft") || host == "pamx1.hotmail.com" -> microsoft
    else -> null
}

// Android returns a raw DNS packet for MX. Only follow compression pointers to decoded suffixes.
internal fun mailFromMx(domain: String, answer: ByteArray): MailSetup? {
    val packet = ByteBuffer.wrap(answer)
    val suffixes = mutableMapOf<Int, String>()
    fun word() = packet.short.toInt() and 0xffff
    fun name(): String {
        val parts = mutableListOf<Pair<Int, String>>()
        var suffix = ""
        while (true) {
            val offset = packet.position()
            val size = packet.get().toInt() and 255
            if (size == 0) break
            if (size >= 192) {
                val pointer = ((size and 63) shl 8) or (packet.get().toInt() and 255)
                suffix = requireNotNull(suffixes[pointer])
                break
            }
            require(size <= 63 && size <= packet.remaining() && parts.size < 127)
            val part = String(ByteArray(size).also { packet.get(it) }, Charsets.US_ASCII)
            require(label.matches(part))
            parts.add(offset to part.lowercase())
        }
        for ((offset, part) in parts.asReversed()) {
            suffix = if (suffix.isEmpty()) part else "$part.$suffix"
            require(suffix.length <= 253)
            suffixes[offset] = suffix
        }
        return suffix
    }
    try {
        word() // The platform matches the transaction ID.
        if (word() and 0xfa0f != 0x8000 || word() != 1) return null
        val count = word()
        packet.position(12)
        if (name() != domain || word() != MX || word() != 1) return null
        var setup: MailSetup? = null
        repeat(count) {
            if (name() != domain || word() != MX || word() != 1) return null
            packet.int // TTL
            val size = word()
            val end = packet.position() + size
            word() // preference
            val match = exchanger(name()) ?: return null
            if (packet.position() != end || (setup != null && setup != match)) return null
            setup = match
        }
        return setup
    } catch (_: BufferUnderflowException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
}
