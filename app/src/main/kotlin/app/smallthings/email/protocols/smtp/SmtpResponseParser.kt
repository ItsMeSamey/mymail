package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import okio.Buffer

/**
 * Parser for SMTP response lines.
 *
 * Supports enhanced status codes as defined in RFC 2034.
 *
 * Unfortunately at least one popular implementation doesn't always send an enhanced status code even though its EHLO
 * response contains the ENHANCEDSTATUSCODES keyword. Begrudgingly, we allow this and other minor standard violations.
 * However, we output a log message when such a case is encountered.
 */
internal class SmtpResponseParser(
    private val logger: SmtpLogger,
    private val input: PeekableInputStream,
) {
    private val state = IntArray(RESPONSE_WIDTH)

    fun readGreeting(): SmtpResponse = readReply(REPLY, null)

    fun readHelloResponse(): SmtpHelloResponse {
        val keywords = mutableMapOf<String, List<String>>()
        val reply = readReply(HELLO, keywords)
        return if (reply.replyCode == 250) SmtpHelloResponse.Hello(reply, keywords) else SmtpHelloResponse.Error(reply)
    }

    fun readResponse(enhancedStatusCodes: Boolean): SmtpResponse =
        readReply(if (enhancedStatusCodes) ENHANCED_REPLY else REPLY, null)

    private fun readReply(mode: Int, keywords: MutableMap<String, List<String>>?): SmtpResponse {
        state.fill(0)
        val texts = mutableListOf<String>()
        while (true) {
            val text = readLine(mode)
            val actions = state[ACTIONS]
            if (actions and WARN_ENHANCED != 0) logEnhancedError()
            if (actions and REJECT_STATUS != 0) {
                val previous = statusCode(state[PREVIOUS])
                val current = statusCode(state[STATUS])
                parserError("Multi-line response with enhanced status codes not matching: $previous != $current")
            }
            if (actions and REJECT_EHLO_EMPTY != 0) parserError("EHLO line must not be empty")
            if (actions and EHLO_KEYWORD != 0) parseEhloLine(text, checkNotNull(keywords))
            if (actions and WARN_EMPTY != 0) logger.log("'textstring' expected, but CR found instead")
            if (actions and WARN_NON_ASCII != 0) logger.log("Text contains characters not allowed in 'textstring'")
            if (actions and KEEP_TEXT != 0) texts.add(text)
            // Native state may advance only on the next scan after this exact
            // delimiter. Rejected lines retain the same stream position.
            expect('\r')
            expect('\n')
            if (actions and MORE_LINE == 0) {
                return SmtpResponse(state[CODE], statusCode(state[STATUS]), texts)
            }
        }
    }

    // One Rust scan per window, not per character. The common single-window
    // line decodes directly from the transport buffer without an Okio segment.
    private fun readLine(mode: Int): String {
        var parts: Buffer? = null
        while (true) {
            val size = input.buffered()
            if (size == 0) parserError("Unexpected end of stream")
            val offset = input.position
            val step = SmtpStatusBackend.responseV1(input.window, offset, size, mode, state)
            if (step < 0) parserError("Invalid SMTP parser state")
            input.consume(state[USED])
            val unusual = state[UNUSUAL]
            if (unusual != 0) logger.log("2nd digit of reply code outside of specified range (0..5): %d", unusual)
            when (step) {
                2 -> parserError(
                    "Multi-line response with reply codes not matching: ${state[EXPECTED]} != ${state[CODE]}",
                )
                3 -> parserError("Unsupported 1st reply code digit: ${state[OFFENDING]}")
                4 -> unexpectedCharacterError(state[OFFENDING].toChar())
            }
            val start = offset + state[TEXT]
            val length = state[USED] - state[TEXT]
            val skip = state[ENHANCED].coerceAtLeast(0) ushr 20
            if (step == 1 && parts == null) return input.window.decodeToString(start + skip, start + length)
            if (length > 0) {
                if (parts == null) parts = Buffer()
                parts.write(input.window, start, length)
            }
            if (step == 1) {
                val joined = checkNotNull(parts)
                joined.skip(skip.toLong())
                return joined.readUtf8()
            }
        }
    }

    private fun expect(expected: Char) {
        val byte = input.read()
        if (byte < 0) parserError("Unexpected end of stream")
        if (byte != expected.code) unexpectedCharacterError(byte.toChar())
    }

    private fun parseEhloLine(text: String, keywords: MutableMap<String, List<String>>) {
        val ends = SmtpStatusBackend.ehloV1(text)
        val name = ends?.let { text.substring(0, it[0]).uppercase() }
        if (ends == null || name == null || name in keywords) {
            logger.log("Ignoring an invalid SMTP EHLO keyword")
            return
        }
        keywords[name] = List(ends.size - 1) { i -> text.substring(ends[i] + 1, ends[i + 1]) }
    }

    private fun statusCode(receipt: Int): EnhancedStatusCode? {
        val statusClass = when (receipt ushr 20) {
            2 -> StatusCodeClass.SUCCESS
            4 -> StatusCodeClass.PERSISTENT_TRANSIENT_FAILURE
            5 -> StatusCodeClass.PERMANENT_FAILURE
            else -> return null
        }

        return EnhancedStatusCode(statusClass, (receipt ushr 10) and 1023, receipt and 1023)
    }

    private fun logEnhancedError() {
        val result = state[ENHANCED]
        val error = when (result) {
            -1 -> "Unexpected end of stream"
            -2 -> "Reply code doesn't match status code class: ${state[STATUS_CLASS]} != ${state[PREFIX].toChar()}"
            else -> unexpectedCharacterMessage((-3 - result).toByte().toInt().toChar())
        }
        logger.log(SmtpResponseParserException(error), "Error parsing enhanced status code")
    }

    private fun unexpectedCharacterMessage(char: Char) = if (char.code in 33..126) {
        "Unexpected character: $char (${char.code})"
    } else {
        "Unexpected character: (${char.code})"
    }

    private fun unexpectedCharacterError(char: Char): Nothing {
        parserError(unexpectedCharacterMessage(char))
    }

    private fun parserError(message: String): Nothing {
        if (logger.isRawProtocolLoggingEnabled) {
            logger.log("SMTP parser rejected response syntax")
        }

        throw SmtpResponseParserException(message)
    }

    // mail_backend::smtp::wire::scan_reply ABI. Receive decisions; the socket,
    // UTF-8 text buffers, EHLO map and diagnostic formatting stay on Android.
    private companion object {
        const val RESPONSE_WIDTH = 27
        const val REPLY = 0
        const val HELLO = 1
        const val ENHANCED_REPLY = 2

        const val CODE = 1
        const val USED = 3
        const val TEXT = 4
        const val OFFENDING = 5
        const val UNUSUAL = 6
        const val ENHANCED = 8
        const val PREFIX = 10
        const val EXPECTED = 20
        const val PREVIOUS = 21
        const val ACTIONS = 23
        const val STATUS = 24
        const val STATUS_CLASS = 25

        const val MORE_LINE = 1 shl 1
        const val KEEP_TEXT = 1 shl 2
        const val EHLO_KEYWORD = 1 shl 3
        const val WARN_EMPTY = 1 shl 4
        const val WARN_NON_ASCII = 1 shl 5
        const val WARN_ENHANCED = 1 shl 6
        const val REJECT_EHLO_EMPTY = 1 shl 7
        const val REJECT_STATUS = 1 shl 8
    }
}
