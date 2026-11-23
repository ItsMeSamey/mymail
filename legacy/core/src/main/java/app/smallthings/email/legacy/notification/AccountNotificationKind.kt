package app.smallthings.email.legacy.notification

internal enum class AccountNotificationKind {
    CertificateErrorIncoming,
    CertificateErrorOutgoing,
    AuthenticationErrorIncoming,
    AuthenticationErrorOutgoing,

    Sync,
    SendFailed,

    SingleMessage,

    NewMailSummary,
}
