package app.smallthings.email.legacy.autocrypt

import java.util.Locale
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.legacy.logging.Log
import okio.ByteString.Companion.decodeBase64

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
