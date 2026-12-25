package app.smallthings.email.legacy.mail

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import org.jetbrains.annotations.VisibleForTesting

/** Release remaining temporary leaves of a fetched message, including leaves inside embedded messages. */
fun Message.fetchedBodyFiles(): Closeable = Closeable {
    val pending = ArrayDeque<Part>()
    pending.add(this)
    var failure: IOException? = null
    while (pending.isNotEmpty()) {
        when (val body = pending.removeLast().body) {
            is Message -> pending.add(body)
            is Multipart -> pending.addAll(body.bodyParts)
            is BinaryTempFileBody -> {
                val file = body.file ?: continue
                try {
                    Files.deleteIfExists(file.toPath())
                } catch (error: IOException) {
                    val previous = failure
                    if (previous == null) failure = error else previous.addSuppressed(error)
                }
            }
        }
    }
    failure?.let { throw it }
}

enum class AuthType(val isUsernameRequired: Boolean, val isPasswordRequired: Boolean) {
    /*
     * The names of these authentication types are saved as strings when
     * settings are exported and are also saved as part of the Server URI stored
     * in the account settings.
     *
     * PLAIN and CRAM_MD5 originally referred to specific SASL authentication
     * mechanisms. Their meaning has since been broadened to mean authentication
     * with unencrypted and encrypted passwords, respectively. Nonetheless,
     * their original names have been retained for backward compatibility with
     * user settings.
     */
    PLAIN(isUsernameRequired = true, isPasswordRequired = true),
    CRAM_MD5(isUsernameRequired = true, isPasswordRequired = true),
    EXTERNAL(isUsernameRequired = true, isPasswordRequired = false),

    /**
     * XOAUTH2 is an OAuth2.0 protocol designed/used by GMail.
     *
     * https://developers.google.com/gmail/xoauth2_protocol#the_sasl_xoauth2_mechanism
     */
    XOAUTH2(isUsernameRequired = true, isPasswordRequired = false),
    NONE(isUsernameRequired = false, isPasswordRequired = false),
}

class AuthenticationFailedException @JvmOverloads constructor(
    message: String,
    throwable: Throwable? = null,
    val messageFromServer: String? = null,
) : MessagingException(message, throwable) {
    val isMessageFromServerAvailable = messageFromServer != null
}

class BoundaryGenerator @VisibleForTesting internal constructor(private val random: SecureRandom) {

    fun generateBoundary(): String {
        return buildString(4 + BOUNDARY_CHARACTER_COUNT) {
            append("----")

            repeat(BOUNDARY_CHARACTER_COUNT) {
                append(BASE36_MAP[random.nextInt(36)])
            }
        }
    }

    companion object {
        private const val BOUNDARY_CHARACTER_COUNT = 30

        private val BASE36_MAP = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
            'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J',
            'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R', 'S', 'T',
            'U', 'V', 'W', 'X', 'Y', 'Z',
        )

        private val INSTANCE = BoundaryGenerator(SecureRandom())

        @JvmStatic
        fun getInstance() = INSTANCE
    }
}

/**
 * A [CertificateException] extension that provides access to the pertinent certificate chain.
 */
class CertificateChainException(
    message: String?,
    val certChain: Array<out X509Certificate>?,
    cause: Throwable?,
) : CertificateException(message, cause)

class CertificateValidationException(
    val certificateChain: List<X509Certificate>,
    cause: Throwable?,
) : MessagingException(cause)

/**
 * Thrown when there's a problem with the client certificate used with TLS.
 */
class ClientCertificateException(
    val error: ClientCertificateError,
    cause: Throwable,
) : MessagingException("Problem with client certificate: $error", true, cause)

enum class ClientCertificateError {
    RetrievalFailure,
    CertificateExpired,
}

enum class ConnectionSecurity {
    NONE,
    STARTTLS_REQUIRED,
    SSL_TLS_REQUIRED,
}

/** A transport failure for which it is known that the message was not accepted. */
open class DefiniteSubmissionFailureException(
    message: String,
    isPermanentFailure: Boolean,
) : MessagingException(message, isPermanentFailure)

data class Header(val name: String, val value: String)

enum class MessageDownloadState {
    ENVELOPE,
    PARTIAL,
    FULL,
}

class MimeType private constructor(
    val type: String,
    val subtype: String,
) {
    override fun toString(): String {
        return "$type/$subtype"
    }

    override fun equals(other: Any?): Boolean {
        return other is MimeType && type == other.type && subtype == other.subtype
    }

    override fun hashCode(): Int {
        return toString().hashCode()
    }

    companion object {
        private const val TOKEN = "([a-zA-Z0-9-!#$%&'*+.^_`{|}~]+)"
        private val MIME_TYPE = Regex("$TOKEN/$TOKEN")

        @JvmStatic
        @JvmName("parse")
        fun String.toMimeType(): MimeType {
            val matchResult = requireNotNull(MIME_TYPE.matchEntire(this)) { "Invalid MIME type: $this" }

            val type = matchResult.groupValues[1].lowercase()
            val subtype = matchResult.groupValues[2].lowercase()

            return MimeType(type, subtype)
        }

        @JvmStatic
        @JvmName("parseOrNull")
        fun String?.toMimeTypeOrNull(): MimeType? {
            return try {
                this?.toMimeType()
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

class MissingCapabilityException(
    val capabilityName: String,
) : MessagingException("Missing capability: $capabilityName", true)

object NetworkTimeouts {
    const val SOCKET_CONNECT_TIMEOUT = 30000
    const val SOCKET_READ_TIMEOUT = 60000
}

/**
 * Container for incoming or outgoing server settings
 */
data class ServerSettings @JvmOverloads constructor(
    @JvmField val type: String,
    @JvmField val host: String,
    @JvmField val port: Int,
    @JvmField val connectionSecurity: ConnectionSecurity,
    @JvmField val authenticationType: AuthType,
    @JvmField val username: String,
    @JvmField val password: String?,
    @JvmField val clientCertificateAlias: String?,
    val extra: Map<String, String?> = emptyMap(),
) {
    val isMissingCredentials: Boolean = when (authenticationType) {
        AuthType.NONE -> false
        AuthType.EXTERNAL -> clientCertificateAlias == null
        AuthType.XOAUTH2 -> username.isBlank()
        else -> username.isBlank() || password.isNullOrBlank()
    }

    init {
        require(type == type.lowercase()) { "type must be all lower case" }
        require(username.contains(LINE_BREAK).not()) { "username must not contain line break" }
        require(password?.contains(LINE_BREAK) != true) { "password must not contain line break" }
    }

    fun newPassword(newPassword: String?): ServerSettings {
        return this.copy(password = newPassword)
    }

    fun newAuthenticationType(authType: AuthType): ServerSettings {
        return this.copy(authenticationType = authType)
    }

    override fun toString(): String {
        return "ServerSettings(type=$type, host=$host, port=$port, " +
            "connectionSecurity=$connectionSecurity, authenticationType=$authenticationType)"
    }

    companion object {
        private val LINE_BREAK = "[\\r\\n]".toRegex()
    }
}
