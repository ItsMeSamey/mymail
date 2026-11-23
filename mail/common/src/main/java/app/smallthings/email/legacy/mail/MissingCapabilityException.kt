package app.smallthings.email.legacy.mail
import app.smallthings.email.core.common.exception.MessagingException

class MissingCapabilityException(
    val capabilityName: String,
) : MessagingException("Missing capability: $capabilityName", true)
