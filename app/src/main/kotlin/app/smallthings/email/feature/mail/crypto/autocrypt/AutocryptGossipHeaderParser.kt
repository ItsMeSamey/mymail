package app.smallthings.email.legacy.autocrypt

import androidx.annotation.VisibleForTesting
import app.smallthings.email.legacy.mail.Part
import java.util.Collections
import app.smallthings.email.legacy.logging.Log

private const val TAG = "AutocryptGossipHeaderParser"

internal object AutocryptGossipHeaderParser {

    fun getAllAutocryptGossipHeaders(part: Part): List<AutocryptGossipHeader> {
        val headers = part.getHeader(AutocryptGossipHeader.AUTOCRYPT_GOSSIP_HEADER)
        val autocryptHeaders = parseAllAutocryptGossipHeaders(headers)
        return Collections.unmodifiableList(autocryptHeaders)
    }

    @VisibleForTesting
    fun parseAutocryptGossipHeader(headerValue: String): AutocryptGossipHeader? =
        AutocryptGrammar.key(headerValue, advisory = false, tag = TAG)?.let { AutocryptGossipHeader(it.addr, it.keyData) }

    private fun parseAllAutocryptGossipHeaders(headers: Array<String>): List<AutocryptGossipHeader> {
        return headers.mapNotNull { header ->
            parseAutocryptGossipHeader(header) ?: run {
                Log.e(TAG, "Encountered malformed autocrypt-gossip header - skipping!")
                null
            }
        }
    }
}
