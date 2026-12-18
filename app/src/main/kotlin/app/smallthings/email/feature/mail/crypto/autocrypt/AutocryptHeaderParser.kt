package app.smallthings.email.legacy.autocrypt

import androidx.annotation.VisibleForTesting
import app.smallthings.email.legacy.mail.Message

internal object AutocryptHeaderParser {

    private const val TAG = "AutocryptHeaderParser"
    fun getValidAutocryptHeader(currentMessage: Message): AutocryptHeader? {
        val headers = currentMessage.getHeader(AutocryptHeader.AUTOCRYPT_HEADER).orEmpty().asList()
        return parseAllAutocryptHeaders(headers).singleOrNull()
    }

    @VisibleForTesting
    fun parseAutocryptHeader(headerValue: String): AutocryptHeader? =
        AutocryptGrammar.key(headerValue, advisory = true, tag = TAG)?.let {
            AutocryptHeader(it.parameters, it.addr, it.keyData, it.mutual)
        }

    private fun parseAllAutocryptHeaders(headers: Collection<String>): List<AutocryptHeader> {
        return headers.mapNotNull(::parseAutocryptHeader)
    }
}
