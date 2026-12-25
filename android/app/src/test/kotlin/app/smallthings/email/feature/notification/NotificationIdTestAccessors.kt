package app.smallthings.email.legacy.notification

import app.smallthings.email.legacy.notification.AccountNotificationKind.*

/** Historical one-kind helpers for synthetic witnesses; production uses the typed allocator. */
internal fun NotificationIds.getFetchingMailNotificationId(accountNumber: Int): Int =
    signedId(accountNumber, offset(Sync, null))

internal fun NotificationIds.getSendFailedNotificationId(accountNumber: Int): Int =
    signedId(accountNumber, offset(SendFailed, null))

internal fun NotificationIds.getCertificateErrorNotificationId(accountNumber: Int, incoming: Boolean): Int =
    signedId(accountNumber, offset(if (incoming) CertificateErrorIncoming else CertificateErrorOutgoing, null))

internal fun NotificationIds.getAuthenticationErrorNotificationId(accountNumber: Int, incoming: Boolean): Int =
    signedId(accountNumber, offset(if (incoming) AuthenticationErrorIncoming else AuthenticationErrorOutgoing, null))

internal fun NotificationIds.getSingleMessageNotificationId(accountNumber: Int, index: Int): Int =
    signedId(accountNumber, offset(SingleMessage, index))
