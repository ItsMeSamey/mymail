package app.smallthings.email.legacy.autocrypt

import androidx.annotation.VisibleForTesting
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.message.CryptoStatus
import java.util.Date
import java.util.Locale
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import org.koin.dsl.module

val autocryptModule = module {
    single {
        AutocryptTransferMessageCreator(
            stringProvider = get(),
        )
    }
}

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

internal data class AutocryptGossipHeader(@JvmField val addr: String, @JvmField val keyData: ByteArray) {
    fun toRawHeaderString() = buildString {
        append(AUTOCRYPT_GOSSIP_HEADER).append(": ")
        append(AUTOCRYPT_PARAM_ADDR).append('=').append(addr).append("; ")
        append(AUTOCRYPT_PARAM_KEY_DATA).append('=')
        append(AutocryptHeader.createFoldedBase64KeyData(keyData))
    }

    override fun equals(other: Any?): Boolean =
        other is AutocryptGossipHeader &&
            addr == other.addr &&
            keyData.contentEquals(other.keyData)

    override fun hashCode(): Int =
        31 * keyData.contentHashCode() + addr.hashCode()

    companion object {
        const val AUTOCRYPT_GOSSIP_HEADER: String = "Autocrypt-Gossip"

        private const val AUTOCRYPT_PARAM_ADDR = "addr"
        private const val AUTOCRYPT_PARAM_KEY_DATA = "keydata"
    }
}

internal object AutocryptGrammar {
    init { MailNativeLibrary.load() }

    private external fun spansV1(header: String): IntArray
    private external fun admissionV1(): ByteArray
    private external fun draftV1(flags: Int): String?
    // Negative means leave the existing editor state alone. Otherwise the
    // low bits are inline/reply, and the upper bits select the existing mode.
    external fun draftEditorV1(header: String): Int
    private val admission by lazy { admissionV1().also { check(it.size == 36) } }

    fun parameters(header: String): MutableMap<String, String> {
        val text = header.replace("\r", "").replace("\n", "")
        val spans = spansV1(text)
        val result = HashMap<String, String>()
        for (i in spans.indices step 4) {
            val name = text.substring(spans[i], spans[i + 1]).lowercase(Locale.US)
            result[name] = text.substring(spans[i + 2], spans[i + 3])
        }
        return result
    }

    class Key(val addr: String, val keyData: ByteArray, val mutual: Boolean, val parameters: Map<String, String>)

    fun key(header: String, advisory: Boolean, tag: String): Key? {
        val parameters = parameters(header)
        val type = parameters.remove(AutocryptHeader.AUTOCRYPT_PARAM_TYPE)
        val encoded = parameters.remove(AutocryptHeader.AUTOCRYPT_PARAM_KEY_DATA)
        val addr = parameters.remove(AutocryptHeader.AUTOCRYPT_PARAM_ADDR)
        val preference = if (advisory) parameters.remove(AutocryptHeader.AUTOCRYPT_PARAM_PREFER_ENCRYPT) else null
        val decoded = encoded?.decodeBase64()
        val facts = bit(type != null && type != AutocryptHeader.AUTOCRYPT_TYPE_1, 0) or
            bit(encoded != null, 1) or bit(decoded != null, 2) or bit(addr != null, 3) or bit(critical(parameters), 4)
        val problem = when (admission[facts].toInt()) {
            0 -> return Key(checkNotNull(addr), checkNotNull(decoded).toByteArray(),
                AutocryptHeader.AUTOCRYPT_PREFER_ENCRYPT_MUTUAL.equals(preference, ignoreCase = true), parameters)
            1 -> if (advisory) "Unsupported type parameter" else "autocrypt: unsupported type parameter"
            2 -> if (advisory) "Missing key parameter" else "autocrypt: missing key parameter"
            3 -> if (advisory) "Error parsing base64 data" else "autocrypt: error parsing base64 data"
            4 -> if (advisory) "No 'to' header found" else "autocrypt: no to header!"
            else -> null
        }
        if (problem != null) Log.e(tag, problem)
        return null
    }

    private fun bit(value: Boolean, at: Int) = if (value) 1 shl at else 0
    private fun critical(parameters: Map<String, String>) = parameters.keys.any { !it.startsWith('_') }

    fun draftHeader(draft: AutocryptDraftStateHeader): String =
        checkNotNull(draftV1(bit(draft.isEncrypt, 0) or bit(draft.isSignOnly, 1) or bit(draft.isReply, 2) or
            bit(draft.isByChoice, 3) or bit(draft.isPgpInline, 4)))
}

data class AutocryptHeader(
    val parameters: Map<String, String>,
    val addr: String,
    val keyData: ByteArray,
    val isPreferEncryptMutual: Boolean,
) {

    fun toRawHeaderString(): String {
        // TODO we don't properly fold lines here. if we want to support parameters, we need to do that somehow
        if (parameters.isNotEmpty()) {
            error("arbitrary parameters not supported")
        }

        return buildString {
            append(AUTOCRYPT_HEADER).append(": ")
            append(AUTOCRYPT_PARAM_ADDR).append('=').append(addr).append("; ")
            if (isPreferEncryptMutual) {
                append(AUTOCRYPT_PARAM_PREFER_ENCRYPT)
                    .append('=').append(AUTOCRYPT_PREFER_ENCRYPT_MUTUAL).append("; ")
            }
            append(AUTOCRYPT_PARAM_KEY_DATA).append("=")
            append(createFoldedBase64KeyData(keyData))
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AutocryptHeader) return false

        return isPreferEncryptMutual == other.isPreferEncryptMutual &&
            keyData.contentEquals(other.keyData) &&
            addr == other.addr &&
            parameters == other.parameters
    }

    override fun hashCode(): Int {
        var result = keyData.contentHashCode()
        result = 31 * result + addr.hashCode()
        result = 31 * result + parameters.hashCode()
        result = 31 * result + if (isPreferEncryptMutual) 1 else 0
        return result
    }

    companion object {
        const val AUTOCRYPT_HEADER = "Autocrypt"

        const val AUTOCRYPT_PARAM_ADDR = "addr"
        const val AUTOCRYPT_PARAM_KEY_DATA = "keydata"

        const val AUTOCRYPT_PARAM_TYPE = "type"
        const val AUTOCRYPT_TYPE_1 = "1"

        const val AUTOCRYPT_PARAM_PREFER_ENCRYPT = "prefer-encrypt"
        const val AUTOCRYPT_PREFER_ENCRYPT_MUTUAL = "mutual"

        private const val HEADER_LINE_LENGTH = 76

        fun createFoldedBase64KeyData(keyData: ByteArray): String {
            val base64KeyData = ByteString.of(data = keyData).base64()
            val result = StringBuilder()

            for (i in base64KeyData.indices step HEADER_LINE_LENGTH) {
                result.append("\r\n ")
                if (i + HEADER_LINE_LENGTH <= base64KeyData.length) {
                    result.append(base64KeyData, i, i + HEADER_LINE_LENGTH)
                } else {
                    result.append(base64KeyData, i, base64KeyData.length)
                }
            }

            return result.toString()
        }
    }
}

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

interface AutocryptStringProvider {
    fun transferMessageSubject(): String
    fun transferMessageBody(): String
}

class AutocryptTransferMessageCreator(
    private val stringProvider: AutocryptStringProvider,
) {
    fun createAutocryptTransferMessage(data: ByteArray, address: Address, hideTimeZone: Boolean): Message {
        try {
            val subjectText = stringProvider.transferMessageSubject()
            val messageText = stringProvider.transferMessageBody()

            val textBodyPart = MimeBodyPart.create(TextBody(messageText))
            val dataBodyPart = MimeBodyPart.create(BinaryMemoryBody(data, "7bit"))
            dataBodyPart.setHeader(MimeHeader.HEADER_CONTENT_TYPE, "application/autocrypt-setup")
            dataBodyPart.setHeader(
                MimeHeader.HEADER_CONTENT_DISPOSITION,
                "attachment; filename=\"autocrypt-setup-message\"",
            )

            val messageBody = MimeMultipart.newInstance()
            messageBody.addBodyPart(textBodyPart)
            messageBody.addBodyPart(dataBodyPart)

            val message = MimeMessage.create()
            MimeMessageHelper.setBody(message, messageBody)

            val nowDate = Date()

            message.setFlag(Flag.X_DOWNLOADED_FULL, true)
            message.subject = subjectText
            message.setHeader("Autocrypt-Setup-Message", "v1")
            message.internalDate = nowDate
            message.addSentDate(
                nowDate,
                hideTimeZone,
            )
            message.setFrom(address)
            message.setHeader("To", address.toEncodedString())

            return message
        } catch (e: MessagingException) {
            throw AssertionError(e)
        }
    }
}
