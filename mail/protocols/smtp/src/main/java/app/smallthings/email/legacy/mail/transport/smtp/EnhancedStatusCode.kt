package app.smallthings.email.legacy.mail.transport.smtp

data class EnhancedStatusCode(
    val statusClass: StatusCodeClass,
    val subject: Int,
    val detail: Int,
)
