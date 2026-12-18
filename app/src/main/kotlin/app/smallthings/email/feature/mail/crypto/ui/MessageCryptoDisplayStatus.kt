package app.smallthings.email.legacy.view

import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.CryptoError
import app.smallthings.email.android.R
import org.openintents.openpgp.OpenPgpDecryptionResult.RESULT_ENCRYPTED
import org.openintents.openpgp.OpenPgpDecryptionResult.RESULT_NOT_ENCRYPTED
import org.openintents.openpgp.OpenPgpSignatureResult.RESULT_NO_SIGNATURE
import org.openintents.openpgp.OpenPgpSignatureResult.RESULT_VALID_KEY_CONFIRMED
import org.openintents.openpgp.OpenPgpSignatureResult.RESULT_VALID_KEY_UNCONFIRMED
import org.openintents.openpgp.OpenPgpSignatureResult.SenderStatusResult.UNKNOWN
import org.openintents.openpgp.OpenPgpSignatureResult.SenderStatusResult.USER_ID_CONFIRMED
import org.openintents.openpgp.OpenPgpSignatureResult.SenderStatusResult.USER_ID_MISSING
import org.openintents.openpgp.OpenPgpSignatureResult.SenderStatusResult.USER_ID_UNCONFIRMED

/** Only Android resource bindings. Tags are checked, never derived from a provider ordinal. */
@Suppress("detekt.UnnecessaryAnnotationUseSiteTarget") // https://github.com/detekt/detekt/issues/8212
enum class MessageCryptoDisplayStatus(
    private val tag: Int,
    @param:AttrRes val colorAttr: Int,
    @param:DrawableRes val statusIconRes: Int,
    @param:StringRes val titleTextRes: Int? = null,
    @param:StringRes val descriptionTextRes: Int? = null,
) {
    LOADING(0, R.attr.openpgp_grey, R.drawable.ic_no_encryption),
    CANCELLED(1, R.attr.openpgp_black, R.drawable.ic_help,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_cancelled),
    DISABLED(2, R.attr.openpgp_grey, R.drawable.ic_no_encryption,
        R.string.crypto_msg_title_plaintext),
    UNENCRYPTED_SIGN_ERROR(3, R.attr.openpgp_grey, R.drawable.ic_help,
        R.string.crypto_msg_title_plaintext, R.string.crypto_msg_unencrypted_sign_error),
    INCOMPLETE_SIGNED(4, R.attr.openpgp_black, R.drawable.ic_help,
        R.string.crypto_msg_title_plaintext, R.string.crypto_msg_incomplete_signed),
    UNENCRYPTED_SIGN_VERIFIED(5, R.attr.openpgp_blue, R.drawable.status_signature_dots_3,
        R.string.crypto_msg_title_unencrypted_signed_e2e, R.string.crypto_msg_unencrypted_sign_verified),
    UNENCRYPTED_SIGN_UNVERIFIED(6, R.attr.openpgp_blue, R.drawable.ic_check_circle,
        R.string.crypto_msg_title_unencrypted_signed_e2e),
    UNENCRYPTED_SIGN_UNKNOWN(7, R.attr.openpgp_orange, R.drawable.ic_help,
        R.string.crypto_msg_title_unencrypted_signed, R.string.crypto_msg_unencrypted_sign_unknown),
    UNENCRYPTED_SIGN_MISMATCH(8, R.attr.openpgp_grey, R.drawable.ic_help,
        R.string.crypto_msg_title_unencrypted_signed, R.string.crypto_msg_unencrypted_sign_mismatch),
    UNENCRYPTED_SIGN_EXPIRED(9, R.attr.openpgp_grey, R.drawable.ic_help,
        R.string.crypto_msg_title_unencrypted_signed, R.string.crypto_msg_unencrypted_sign_expired),
    UNENCRYPTED_SIGN_REVOKED(10, R.attr.openpgp_grey, R.drawable.ic_help,
        R.string.crypto_msg_title_unencrypted_signed, R.string.crypto_msg_unencrypted_sign_revoked),
    UNENCRYPTED_SIGN_INSECURE(11, R.attr.openpgp_grey, R.drawable.ic_help,
        R.string.crypto_msg_title_unencrypted_signed, R.string.crypto_msg_unencrypted_sign_insecure),
    ENCRYPTED_SIGN_VERIFIED(12, R.attr.openpgp_green, R.drawable.status_lock_dots_3,
        R.string.crypto_msg_title_encrypted_signed_e2e, R.string.crypto_msg_encrypted_sign_verified),
    ENCRYPTED_SIGN_UNVERIFIED(13, R.attr.openpgp_green, R.drawable.ic_lock,
        R.string.crypto_msg_title_encrypted_signed_e2e),
    ENCRYPTED_SIGN_UNKNOWN(14, R.attr.openpgp_orange, R.drawable.ic_help,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_unknown),
    ENCRYPTED_SIGN_MISMATCH(15, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_mismatch),
    ENCRYPTED_SIGN_EXPIRED(16, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_expired),
    ENCRYPTED_SIGN_REVOKED(17, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_revoked),
    ENCRYPTED_SIGN_INSECURE(18, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_insecure),
    ENCRYPTED_SIGN_ERROR(19, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_sign_error),
    ENCRYPTED_INSECURE(20, R.attr.openpgp_red, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_signed, R.string.crypto_msg_encrypted_insecure),
    ENCRYPTED_UNSIGNED(21, R.attr.openpgp_grey, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_unsigned, R.string.crypto_msg_encrypted_unsigned),
    ENCRYPTED_ERROR(22, R.attr.openpgp_red, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_encrypted_error),
    INCOMPLETE_ENCRYPTED(23, R.attr.openpgp_black, R.drawable.ic_help,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_encrypted_incomplete),
    ENCRYPTED_NO_PROVIDER(24, R.attr.openpgp_red, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_encrypted_no_provider),
    UNSUPPORTED_ENCRYPTED(25, R.attr.openpgp_red, R.drawable.status_lock_error,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_unsupported_encrypted),
    UNSUPPORTED_SIGNED(26, R.attr.openpgp_grey, R.drawable.ic_no_encryption,
        R.string.crypto_msg_title_encrypted_unknown, R.string.crypto_msg_unsupported_signed);

    private val badge: Int get() = ReaderSecurity.badge(tag)
    val isEnabled: Boolean get() = (badge and 32) != 0
    fun hasAssociatedKey(): Boolean = (badge and 8) != 0
    val isUnknownKey: Boolean get() = (badge and 16) != 0

    enum class Panel { DISABLED, MESSAGE, LOADING, CANCELLED, INCOMPLETE, ERROR, MISSING_PROVIDER }

    val panel: Panel
        get() = when (badge and 7) {
            0 -> Panel.DISABLED
            1 -> Panel.MESSAGE
            2 -> Panel.LOADING
            3 -> Panel.CANCELLED
            4 -> Panel.INCOMPLETE
            5 -> Panel.ERROR
            6 -> Panel.MISSING_PROVIDER
            else -> error("Invalid security panel")
        }

    companion object {
        @JvmStatic
        fun fromResultAnnotation(cryptoResult: CryptoResultAnnotation?): MessageCryptoDisplayStatus {
            val error = when (cryptoResult?.errorType) {
                null -> return DISABLED
                CryptoError.OPENPGP_OK -> return fromProvider(cryptoResult)
                CryptoError.OPENPGP_UI_CANCELED -> 1
                CryptoError.OPENPGP_SIGNED_API_ERROR -> 2
                CryptoError.OPENPGP_ENCRYPTED_API_ERROR -> 3
                CryptoError.OPENPGP_SIGNED_BUT_INCOMPLETE -> 4
                CryptoError.OPENPGP_ENCRYPTED_BUT_INCOMPLETE -> 5
                CryptoError.SIGNED_BUT_UNSUPPORTED -> 6
                CryptoError.ENCRYPTED_BUT_UNSUPPORTED -> 7
                CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER -> 8
            }
            return resolve(ReaderSecurity.status(error, 0, 0, 0))
        }

        private fun fromProvider(cryptoResult: CryptoResultAnnotation): MessageCryptoDisplayStatus {
            var signatureResult = cryptoResult.openPgpSignatureResult
            val decryptionResult = cryptoResult.openPgpDecryptionResult
            if (decryptionResult == null || signatureResult == null) {
                throw AssertionError("Both OpenPGP results must be non-null at this point!")
            }
            if (signatureResult.result == RESULT_NO_SIGNATURE && cryptoResult.hasEncapsulatedResult()) {
                val nested = cryptoResult.encapsulatedResult
                if (nested.isOpenPgpResult) {
                    signatureResult = nested.openPgpSignatureResult
                        ?: throw AssertionError("OpenPGP must contain signature result at this point!")
                }
            }
            // Preserve provider access order. An insecure/invalid envelope has no second
            // signature lookup. Only a valid key has a meaningful sender status.
            val envelope = decryptionResult.getResult()
            val signature = if (envelope == RESULT_NOT_ENCRYPTED || envelope == RESULT_ENCRYPTED) {
                signatureResult.result
            } else RESULT_NO_SIGNATURE
            val sender = if (signature == RESULT_VALID_KEY_CONFIRMED || signature == RESULT_VALID_KEY_UNCONFIRMED) {
                when (signatureResult.senderStatusResult!!) {
                    UNKNOWN -> 0
                    USER_ID_CONFIRMED -> 1
                    USER_ID_UNCONFIRMED -> 2
                    USER_ID_MISSING -> 3
                }
            } else 0
            return resolve(ReaderSecurity.status(0, envelope, signature, sender))
        }

        private fun resolve(code: Int): MessageCryptoDisplayStatus = when (code) {
            -1 -> throw AssertionError("all cases must be handled, this is a bug!")
            -2 -> error("unhandled encrypted result case!")
            else -> entries.getOrNull(code)?.takeIf { it.tag == code } ?: error("Invalid security badge")
        }
    }
}

internal object ReaderSecurity {
    init { MailNativeLibrary.load() }
    private external fun catalog(): ByteArray
    private val badges = catalog().also { check(it.size == MessageCryptoDisplayStatus.entries.size) }
    fun badge(tag: Int) = badges[tag].toInt()
    external fun status(error: Int, envelope: Int, signature: Int, sender: Int): Int
    external fun interaction(pending: Boolean, event: Int, success: Boolean): Int
}
