package app.smallthings.email.compat.feature.account.server.settings.domain

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidatePassword.ValidatePasswordError
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess
import net.thunderbird.components.core.outcome.Outcome

private const val IMAP_PROTOCOL = 1

internal enum class ServerProtocol(val wire: Int) {
    Imap(IMAP_PROTOCOL), Pop3(2), Smtp(3);

    private val ports = ServerFormNative.defaultPortsV1(wire)
    fun defaultPort(security: ConnectionSecurity): Long =
        (if (security == ConnectionSecurity.TLS) ports ushr 16 else ports and 0xffff).toLong()
}

internal fun String.normalizedServerUsername(original: String?): String =
    original?.takeIf { it == this } ?: trim()

internal object ServerFormNative {
    init { MailNativeLibrary.load() }

    @JvmStatic external fun defaultPortsV1(protocol: Int): Int
    @JvmStatic private external fun submitV1(protocol: Int, auth: Int, server: String, port: Long, facts: Int): Int

    private const val SERVER_ERROR_MASK = 3
    private const val PORT_PRESENT = 1
    private const val USERNAME_BLANK = 2
    private const val PASSWORD_BLANK = 4
    private const val PASSWORD_LINE_BREAK = 8
    private const val PREFIX_EMPTY = 16
    private const val PREFIX_BLANK = 32
    private const val PREFIX_UNCHANGED = 64
    private const val JAVA_I_FOLD = 128
    private const val USERNAME_LINE_BREAK = 256

    // Preserve platform case folding from the original case-insensitive DNS label grammar.
    // The JDK includes dotted and dotless I, while Android ICU includes only long S and Kelvin sign.
    private val hostCaseFacts = if (Regex("[a-z]", RegexOption.IGNORE_CASE).matches("ı")) JAVA_I_FOLD else 0

    // The low two submit bits describe only the host, independent of the other fields.
    fun acceptsHost(host: String): Boolean =
        submitV1(IMAP_PROTOCOL, 0, host, 0L, hostCaseFacts) and SERVER_ERROR_MASK == 0

    fun validate(
        protocol: ServerProtocol, authentication: AuthenticationType, server: String,
        port: Long?, username: String, password: String, prefix: String = "", originalPrefix: String? = null,
    ): ServerFormValidation {
        val auth = when (authentication) {
            AuthenticationType.None -> 0
            AuthenticationType.PasswordCleartext -> 1
            AuthenticationType.PasswordEncrypted -> 2
            AuthenticationType.ClientCertificate -> 3
            AuthenticationType.OAuth2 -> 4
        }
        var facts = hostCaseFacts
        if (port != null) facts = facts or PORT_PRESENT
        if (username.isBlank()) facts = facts or USERNAME_BLANK
        if ('\r' in username || '\n' in username) facts = facts or USERNAME_LINE_BREAK
        if (password.isBlank()) facts = facts or PASSWORD_BLANK
        if ('\r' in password || '\n' in password) facts = facts or PASSWORD_LINE_BREAK
        if (prefix.isEmpty()) facts = facts or PREFIX_EMPTY
        if (prefix.isBlank()) facts = facts or PREFIX_BLANK
        if (prefix == originalPrefix) facts = facts or PREFIX_UNCHANGED
        val result = submitV1(protocol.wire, auth, server, port ?: 0L, facts)
        if (result == 0) return allValid
        return ServerFormValidation(
            server = outcome(result and SERVER_ERROR_MASK, ValidateServerError.EmptyServer, ValidateServerError.InvalidHostnameOrIpAddress),
            port = outcome(result ushr 2 and 3, ValidatePortError.EmptyPort, ValidatePortError.InvalidPort),
            username = outcome(
                result ushr 4 and 3, ValidateUsernameError.EmptyUsername, ValidateUsernameError.ContainsLineBreak,
            ),
            password = outcome(result ushr 6 and 3, ValidatePasswordError.EmptyPassword, ValidatePasswordError.ContainsLineBreak),
            imapPrefix = outcome(result ushr 8 and 3, ValidateImapPrefixError.BlankImapPrefix),
        )
    }

    private val success = ValidationSuccess
    private val allValid = ServerFormValidation(success, success, success, success, success)

    private fun outcome(code: Int, first: ValidationError, second: ValidationError? = null): ValidationOutcome = when (code) {
        0 -> success
        1 -> Outcome.Failure(first)
        2 -> Outcome.Failure(checkNotNull(second))
        else -> error("Unknown server field validation result")
    }
}

data class ServerFormValidation(
    val server: ValidationOutcome, val port: ValidationOutcome, val username: ValidationOutcome,
    val password: ValidationOutcome, val imapPrefix: ValidationOutcome = ValidationSuccess,
) {
    val valid: Boolean get() = server is Outcome.Success && port is Outcome.Success && username is Outcome.Success &&
        password is Outcome.Success && imapPrefix is Outcome.Success
}

internal sealed interface ValidateServerError : ValidationError {
    data object EmptyServer : ValidateServerError
    data object InvalidHostnameOrIpAddress : ValidateServerError
}

internal sealed interface ValidatePortError : ValidationError {
    data object EmptyPort : ValidatePortError
    data object InvalidPort : ValidatePortError
}

internal sealed interface ValidateUsernameError : ValidationError {
    data object EmptyUsername : ValidateUsernameError
    data object ContainsLineBreak : ValidateUsernameError
}

internal sealed interface ValidateImapPrefixError : ValidationError {
    data object BlankImapPrefix : ValidateImapPrefixError
}
