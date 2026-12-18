package app.smallthings.email.legacy.autocrypt

/** Frozen address-independent parser for parity with the live Rust receipt. */
internal class AutocryptDraftStateHeaderParser {

    fun parseAutocryptDraftStateHeader(headerValue: String): AutocryptDraftStateHeader? {
        val parameters = AutocryptGrammar.parameters(headerValue)
        val encrypt = parameters.remove(AutocryptDraftStateHeader.PARAM_ENCRYPT)
        val sign = parameters.remove(AutocryptDraftStateHeader.PARAM_SIGN_ONLY)
        val reply = parameters.remove(AutocryptDraftStateHeader.PARAM_IS_REPLY)
        val choice = parameters.remove(AutocryptDraftStateHeader.PARAM_BY_CHOICE)
        val inlineMode = parameters.remove(AutocryptDraftStateHeader.PARAM_PGP_INLINE)
        if (encrypt == null || parameters.keys.any { !it.startsWith('_') }) return null
        val yes = AutocryptDraftStateHeader.VALUE_YES
        return AutocryptDraftStateHeader(encrypt == yes, sign == yes, reply == yes, choice == yes, inlineMode == yes, parameters)
    }
}
