package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.net.HostNameUtils
import app.smallthings.email.core.common.net.Hostname
import app.smallthings.email.core.common.net.Port
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import app.smallthings.email.legacy.logging.Log
import java.io.InputStream
import java.io.InputStreamReader
import java.util.function.LongUnaryOperator
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

private const val TAG = "RealAutoconfigParser"

internal class RealAutoconfigParser : AutoconfigParser {
    override fun parseSettings(inputStream: InputStream, email: EmailAddress): AutoconfigParserResult {
        return try {
            val host = XmlHost(inputStream, email)
            MailNativeLibrary.load()
            val result = parseV1(host)
            if (result == 0) checkNotNull(host.result) else host.error(result)
        } catch (e: XmlPullParserException) {
            AutoconfigParserResult.ParserError(error = AutoconfigParserException("Error parsing Autoconfig XML", e))
        } catch (e: AutoconfigParserException) {
            AutoconfigParserResult.ParserError(e)
        }
    }

    private external fun parseV1(callback: LongUnaryOperator): Int
}

/** Android XML, platform validation, and DTO assembly. Rust calls effects in document order. */
private class XmlHost(inputStream: InputStream, private val email: EmailAddress) : LongUnaryOperator {
    private val parser = XmlPullParserFactory.newInstance().newPullParser().apply {
        setInput(InputStreamReader(inputStream))
    }
    // Only active Rust grammar scopes (config/provider/server/text or a skipped root).
    private val openNames = ArrayDeque<String>(4)
    private var text = ""
    private var incoming = mutableListOf<IncomingServerSettings>()
    private var outgoing = mutableListOf<OutgoingServerSettings>()
    private var auth = mutableListOf<AuthenticationType>()
    private var hostname: Hostname? = null
    private var port: Port? = null
    private var username: String? = null
    private var security: ConnectionSecurity? = null
    var result: AutoconfigParserResult.Settings? = null
        private set

    override fun applyAsLong(action: Long): Long {
        when (action.toInt() and 255) {
            0 -> return next()
            1 -> {
                val id = parser.getAttributeValue(null, "id") ?: fail("Missing 'emailProvider.id' attribute")
                if (!id.isValidHostname()) fail("Invalid 'emailProvider.id' attribute")
                incoming = mutableListOf()
                outgoing = mutableListOf()
            }
            2, 3 -> {
                val type = parser.getAttributeValue(null, "type")
                if (type != (if (action == 2L) "imap" else "smtp")) {
                    Log.d(TAG, "Unsupported '%s[type]' value: '%s'", parser.name, type)
                    return 0
                }
                hostname = null
                port = null
                username = null
                auth = mutableListOf()
                security = null
            }
            4 -> text = ""
            5 -> text = parser.text
            6 -> return if (text.replaceVariables().isValidHostname()) 1 else 0
            7 -> hostname = try {
                HostNameUtils.cleanUpHostName(text.replaceVariables()).toHostname()
            } catch (_: IllegalArgumentException) {
                fail("Invalid 'hostname' value: '$text'")
            }
            8 -> port = try {
                text.toInt().toPort()
            } catch (_: IllegalArgumentException) {
                fail("Invalid 'port' value: '$text'")
            }
            9 -> username = text.replaceVariables()
            10 -> {
                val value = when (text) {
                    "OAuth2" -> AuthenticationType.OAuth2
                    "password-cleartext" -> AuthenticationType.PasswordCleartext
                    "password-encrypted" -> AuthenticationType.PasswordEncrypted
                    else -> {
                        Log.d(TAG, "Ignoring unknown 'authentication' value '$text'")
                        return 0
                    }
                }
                auth.add(value)
            }
            11 -> security = when (text) {
                "SSL" -> ConnectionSecurity.TLS
                "STARTTLS" -> ConnectionSecurity.StartTLS
                else -> fail("Unknown 'socketType' value: '$text'")
            }
            12 -> incoming.add(ImapServerSettings(
                checkNotNull(hostname), checkNotNull(port), checkNotNull(security), auth.toList(), checkNotNull(username),
            ))
            13 -> outgoing.add(SmtpServerSettings(
                checkNotNull(hostname), checkNotNull(port), checkNotNull(security), auth.toList(), checkNotNull(username),
            ))
            14 -> result = AutoconfigParserResult.Settings(incoming, outgoing)
            15 -> Log.d(TAG, "Skipping element '%s'", parser.name)
            16 -> fail("End of document reached while reading element '${openNames.last()}'")
            17 -> {
                check(openNames.size < 4)
                openNames.addLast(parser.name)
            }
            18 -> openNames.removeLast()
            else -> fail("Invalid autoconfig effect")
        }
        return 1
    }

    private fun next(): Long {
        val event = when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> 0
            XmlPullParser.END_TAG -> 1
            XmlPullParser.TEXT -> 2
            XmlPullParser.START_TAG -> when (parser.name) {
                "clientConfig" -> 4
                "emailProvider" -> 5
                "domain" -> 6
                "incomingServer" -> 7
                "outgoingServer" -> 8
                "hostname" -> 9
                "port" -> 10
                "username" -> 11
                "authentication" -> 12
                "socketType" -> 13
                else -> 14
            }
            else -> 3
        }
        return (parser.depth.toLong() shl 8) or event.toLong()
    }

    fun error(result: Int): Nothing = fail(when (result) {
        1 -> "Missing 'clientConfig' element"
        2 -> "Missing 'emailProvider' element"
        3 -> "Valid 'domain' element required"
        4 -> "No supported 'incomingServer' element found"
        5 -> "No supported 'outgoingServer' element found"
        6 -> "Missing 'hostname' element"
        7 -> "Missing 'port' element"
        8 -> "Missing 'username' element"
        9 -> "No usable 'authentication' element found"
        10 -> "Missing 'socketType' element"
        11 -> "Expected text, but got ${XmlPullParser.TYPES[parser.eventType]}"
        else -> "Invalid autoconfig parser state"
    })

    private fun String.isValidHostname(): Boolean =
        HostNameUtils.isValidHostNameOrIP(HostNameUtils.cleanUpHostName(this))

    private fun String.replaceVariables(): String =
        replace("%EMAILDOMAIN%", email.domain.normalized)
            .replace("%EMAILLOCALPART%", email.localPart)
            .replace("%EMAILADDRESS%", email.address)

    private fun fail(message: String): Nothing = throw AutoconfigParserException(message)
}
