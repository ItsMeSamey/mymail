package app.smallthings.email.legacy.mail.transport.smtp

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.ClientCertificateError.CertificateExpired
import app.smallthings.email.legacy.mail.ClientCertificateError.RetrievalFailure
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException
import app.smallthings.email.legacy.mail.MissingCapabilityException
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult.ClientCertificateError
import app.smallthings.email.legacy.mail.server.ServerSettingsValidator
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.IOException
import okio.Buffer

data class EnhancedStatusCode(
    val statusClass: StatusCodeClass,
    val subject: Int,
    val detail: Int,
)

/**
 * Exception that is thrown when the server sends a negative reply (reply codes 4xx or 5xx).
 */
open class NegativeSmtpReplyException(
    val replyCode: Int,
    val replyText: String,
    val enhancedStatusCode: EnhancedStatusCode? = null,
) : DefiniteSubmissionFailureException(
    "Negative SMTP reply: $replyCode",
    SmtpStatusBackend.reply(replyCode).permanent,
)

internal sealed interface SmtpHelloResponse {
    val response: SmtpResponse

    data class Error(override val response: SmtpResponse) : SmtpHelloResponse
    data class Hello(override val response: SmtpResponse, val keywords: Map<String, List<String>>) : SmtpHelloResponse
}

interface SmtpLogger {
    val isRawProtocolLoggingEnabled: Boolean

    fun log(message: String, vararg args: Any?) = log(throwable = null, message, *args)

    fun log(throwable: Throwable?, message: String, vararg args: Any?)
}

internal data class SmtpResponse(
    val replyCode: Int,
    val enhancedStatusCode: EnhancedStatusCode?,
    val texts: List<String>,
) {
    val disposition = SmtpStatusBackend.reply(replyCode)
    val isNegativeResponse get() = disposition.negative

    val joinedText: String
        get() = texts.joinToString(separator = " ")

    fun toLogString(linePrefix: String): String = buildString {
        append(linePrefix)
        append(replyCode)
        appendIfNotNull(enhancedStatusCode, prefix = ' ')
        if (texts.isNotEmpty()) {
            append(" [omitted]")
        }
    }

    private fun StringBuilder.appendIfNotNull(enhancedStatusCode: EnhancedStatusCode?, prefix: Char) {
        if (enhancedStatusCode != null) {
            append(prefix)
            append(enhancedStatusCode.statusClass.codeClass)
            append('.')
            append(enhancedStatusCode.subject)
            append('.')
            append(enhancedStatusCode.detail)
        }
    }
}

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

class SmtpResponseParserException(message: String) : RuntimeException(message)

class SmtpServerSettingsValidator(
    private val trustedSocketFactory: TrustedSocketFactory,
    private val oAuth2TokenProviderFactory: OAuth2TokenProviderFactory?,
) : ServerSettingsValidator {

    @Suppress("TooGenericExceptionCaught")
    override fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult {
        val oAuth2TokenProvider = createOAuth2TokenProviderOrNull(authStateStorage)
        val smtpTransport = SmtpTransport(serverSettings, trustedSocketFactory, oAuth2TokenProvider)

        return try {
            smtpTransport.checkSettings()

            ServerSettingsValidationResult.Success
        } catch (e: AuthenticationFailedException) {
            ServerSettingsValidationResult.AuthenticationError(e.messageFromServer)
        } catch (e: CertificateValidationException) {
            ServerSettingsValidationResult.CertificateError(e.certificateChain)
        } catch (e: NegativeSmtpReplyException) {
            ServerSettingsValidationResult.ServerError(e.replyText)
        } catch (e: MissingCapabilityException) {
            ServerSettingsValidationResult.MissingServerCapabilityError(e.capabilityName)
        } catch (e: ClientCertificateException) {
            when (e.error) {
                RetrievalFailure -> ClientCertificateError.ClientCertificateRetrievalFailure
                CertificateExpired -> ClientCertificateError.ClientCertificateExpired
            }
        } catch (e: MessagingException) {
            val cause = e.cause
            if (cause is IOException) {
                ServerSettingsValidationResult.NetworkError(cause)
            } else {
                ServerSettingsValidationResult.UnknownError(e)
            }
        } catch (e: IOException) {
            ServerSettingsValidationResult.NetworkError(e)
        } catch (e: Exception) {
            ServerSettingsValidationResult.UnknownError(e)
        }
    }

    private fun createOAuth2TokenProviderOrNull(authStateStorage: AuthStateStorage?): OAuth2TokenProvider? {
        return authStateStorage?.let {
            oAuth2TokenProviderFactory?.create(it)
        }
    }
}

enum class StatusCodeClass(val codeClass: Int) {
    SUCCESS(2),
    PERSISTENT_TRANSIENT_FAILURE(4),
    PERMANENT_FAILURE(5),
}
