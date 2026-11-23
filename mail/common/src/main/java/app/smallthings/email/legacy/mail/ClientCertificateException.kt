package app.smallthings.email.legacy.mail
import app.smallthings.email.core.common.exception.MessagingException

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
