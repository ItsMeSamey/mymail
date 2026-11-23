package app.smallthings.email.legacy.mail

import java.security.cert.X509Certificate
import app.smallthings.email.core.common.exception.MessagingException

class CertificateValidationException(
    val certificateChain: List<X509Certificate>,
    cause: Throwable?,
) : MessagingException(cause)
