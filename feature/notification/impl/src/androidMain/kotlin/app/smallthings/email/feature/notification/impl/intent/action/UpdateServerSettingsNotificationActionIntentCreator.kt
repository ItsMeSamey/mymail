package app.smallthings.email.feature.notification.impl.intent.action

import android.app.PendingIntent
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import androidx.core.app.PendingIntentCompat
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction

private const val TAG = "UpdateServerSettingsNotificationActionIntentCreator"

class UpdateServerSettingsNotificationActionIntentCreator(
    private val context: Context,
    private val logger: Logger,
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
            is NotificationAction.UpdateIncomingServerSettings -> {
                action.accountNumber to FeatureLauncherActivity.getIntent(
                    context = context,
                    target = FeatureLauncherTarget.AccountEditIncomingSettings(action.accountId),
                )
            }

            is NotificationAction.UpdateOutgoingServerSettings -> {
                action.accountNumber to FeatureLauncherActivity.getIntent(
                    context = context,
                    target = FeatureLauncherTarget.AccountEditOutgoingSettings(action.accountId),
                )
            }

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
