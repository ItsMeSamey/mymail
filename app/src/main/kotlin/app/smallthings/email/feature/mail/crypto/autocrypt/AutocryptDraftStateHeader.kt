package app.smallthings.email.legacy.autocrypt

import app.smallthings.email.legacy.message.CryptoStatus

data class AutocryptDraftStateHeader(
    val isEncrypt: Boolean,
    val isSignOnly: Boolean,
    val isReply: Boolean,
    val isByChoice: Boolean,
    val isPgpInline: Boolean,
    val parameters: Map<String, String> = mapOf(),
) {

    fun toHeaderValue(): String = AutocryptGrammar.draftHeader(this)

    companion object {
        const val AUTOCRYPT_DRAFT_STATE_HEADER = "Autocrypt-Draft-State"

        const val PARAM_ENCRYPT = "encrypt"

        const val PARAM_IS_REPLY = "_is-reply-to-encrypted"
        const val PARAM_BY_CHOICE = "_by-choice"
        const val PARAM_PGP_INLINE = "_pgp-inline"
        const val PARAM_SIGN_ONLY = "_sign-only"

        const val VALUE_YES = "yes"

        @JvmStatic
        fun fromCryptoStatus(cryptoStatus: CryptoStatus): AutocryptDraftStateHeader {
            if (cryptoStatus.isSignOnly) {
                return AutocryptDraftStateHeader(
                    false,
                    true,
                    cryptoStatus.isReplyToEncrypted,
                    cryptoStatus.isUserChoice(),
                    cryptoStatus.isPgpInlineModeEnabled,
                    mapOf(),
                )
            }
            return AutocryptDraftStateHeader(
                cryptoStatus.isEncryptionEnabled,
                false,
                cryptoStatus.isReplyToEncrypted,
                cryptoStatus.isUserChoice(),
                cryptoStatus.isPgpInlineModeEnabled,
                mapOf(),
            )
        }
    }
}
