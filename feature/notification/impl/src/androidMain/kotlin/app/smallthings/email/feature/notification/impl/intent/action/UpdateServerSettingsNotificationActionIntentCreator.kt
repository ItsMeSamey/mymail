package app.smallthings.email.feature.notification.impl.intent.action

import android.app.PendingIntent
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import android.content.Intent
import androidx.core.app.PendingIntentCompat
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction

class UpdateServerSettingsNotificationActionIntentCreator(
    private val context: Context,
    private val incomingSettingsIntent: (AccountId) -> Intent,
    private val outgoingSettingsIntent: (AccountId) -> Intent,
) : NotificationActionIntentCreator<AuthenticationErrorNotification, NotificationAction> {
    override fun accept(notification: Notification, action: NotificationAction): Boolean =
        notification is AuthenticationErrorNotification &&
            (
                action is NotificationAction.UpdateIncomingServerSettings ||
                    action is NotificationAction.UpdateOutgoingServerSettings
                )

    override fun create(
        notification: AuthenticationErrorNotification,
        action: NotificationAction,
    ): PendingIntent? {
        val (accountNumber, intent) = when (action) {
            is NotificationAction.UpdateIncomingServerSettings ->
                action.accountNumber to incomingSettingsIntent(action.accountId)

            is NotificationAction.UpdateOutgoingServerSettings ->
                action.accountNumber to outgoingSettingsIntent(action.accountId)

            else -> error("Unsupported notification action")
        }

        return PendingIntentCompat.getActivity(
            context,
            accountNumber,
            intent,
            FLAG_UPDATE_CURRENT,
            false,
        )
    }
}
