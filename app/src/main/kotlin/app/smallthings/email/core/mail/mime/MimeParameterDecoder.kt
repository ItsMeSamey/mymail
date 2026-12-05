package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.backend.MailNativeLibrary
import java.nio.charset.Charset
import java.nio.charset.IllegalCharsetNameException

/** The native parser owns RFC 2045/2231 syntax, ordering and continuation reconstruction. */
object MimeParameterDecoder {
    @JvmStatic
    fun decode(headerBody: String): MimeValue = decode(headerBody, 2)

    fun decodeBasic(headerBody: String): MimeValue = decode(headerBody, 1)

    @JvmStatic
    fun extractHeaderValue(headerBody: String): String {
        MailNativeLibrary.load()
        return parse(headerBody, 0)
    }

    @JvmStatic private external fun parse(header: String, mode: Int): String

    @JvmStatic private fun supportsCharset(name: String): Boolean =
        try { Charset.isSupported(name) } catch (_: IllegalCharsetNameException) { false }

    @JvmStatic private fun fail(message: String, index: Int) {
        throw MimeHeaderParserException(message, index)
    }

    private fun decode(header: String, mode: Int): MimeValue {
        MailNativeLibrary.load()
        val result = Records(parse(header, mode))
        val value = result.text()
        if (result.done) return MimeValue(value)

        val parameters = linkedMapOf<String, String>()
        val ignored = mutableListOf<Pair<String, String>>()
        var error: Int? = null
        while (!result.done) {
            when (result.tag()) {
                PLAIN -> parameters[result.text()] = result.text()
                WORD -> parameters[result.text()] = DecoderUtil.decodeEncodedWords(result.text(), null)
                IGNORED -> ignored.add(result.text() to result.text())
                EXTENDED -> {
                    val name = result.text()
                    val charset = Charset.forName(result.text())
                    parameters[name] = buildString {
                        while (true) {
                            when (result.tag()) {
                                BYTES -> append(String(result.bytes(), charset))
                                LITERAL -> append(result.text())
                                END -> break
                                else -> error("Invalid MIME continuation record")
                            }
                        }
                    }
                }
                PARSE_ERROR -> error = result.length()
                else -> error("Invalid MIME parameter record")
            }
        }
        return MimeValue(value, parameters, ignored, error)
    }

    private const val PLAIN = 1
    private const val WORD = 2
    private const val IGNORED = 3
    private const val EXTENDED = 4
    private const val BYTES = 5
    private const val LITERAL = 6
    private const val END = 7
    private const val PARSE_ERROR = 8

    /** Length-prefixed UTF-16 preserves arbitrary quoted strings and Java error offsets. */
    private class Records(private val wire: String) {
        private var pos = 0
        val done get() = pos == wire.length
        fun tag() = wire[pos++].code
        fun length() = (tag() shl 16) or tag()
        fun text(): String {
            val size = length()
            val start = pos
            pos += size
            return wire.substring(start, pos)
        }
        fun bytes() = ByteArray(length()) { tag().toByte() }
    }
}
