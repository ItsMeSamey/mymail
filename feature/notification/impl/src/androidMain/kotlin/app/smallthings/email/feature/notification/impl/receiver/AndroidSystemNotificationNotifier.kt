package app.smallthings.email.feature.notification.impl.receiver

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlin.time.ExperimentalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.NotificationRegistry
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.content.MailNotification
import app.smallthings.email.feature.notification.api.R as NotificationResources
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.style.SystemNotificationStyle
import app.smallthings.email.feature.notification.impl.ui.action.NotificationActionCreator

private const val TAG = "AndroidSystemNotificationNotifier"
private const val SYSTEM_NOTIFICATION_TAG = "email.notification.system"

@OptIn(ExperimentalTime::class)
internal class AndroidSystemNotificationNotifier(
    private val logger: Logger,
    private val applicationContext: Context,
    private val notificationRegistry: NotificationRegistry,
    private val notificationActionCreator: NotificationActionCreator<SystemNotification>,
) : SystemNotificationNotifier {
    private val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(applicationContext)

    override suspend fun show(
        notification: SystemNotification,
    ): NotificationId {
        logger.debug(TAG) { "Showing system notification" }
        val id = notificationRegistry.register(notification)
        val androidNotification = notification.toAndroidNotification()
        notificationManager.notify(SYSTEM_NOTIFICATION_TAG, id.value, androidNotification)
        return id
    }

    override suspend fun dismiss(id: NotificationId) {
        logger.debug(TAG) { "dismiss() called with: id = $id" }
        notificationManager.cancel(SYSTEM_NOTIFICATION_TAG, id.value)
        notificationRegistry.unregister(id)
    }

    override fun dispose() {
        logger.debug(TAG) { "dispose() called" }
    }

    private suspend fun SystemNotification.toAndroidNotification(): Notification {
        logger.debug(TAG) { "Rendering system notification" }
        val systemNotification = this
        return NotificationCompat
            .Builder(applicationContext, channel.id)
            .apply {
                setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                setSmallIcon(
                    checkNotNull(icon.systemNotificationIcon) {
                        "A icon is required to display a system notification"
                    },
                )
                setContentTitle(title)
                setTicker(accessibilityText)
                contentText?.let(::setContentText)
                subText?.let(::setSubText)
                setOngoing(severity.dismissable.not())
                setWhen(createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds())
                createPublicVersion()?.let(::setPublicVersion)

                val overrideTap = systemNotification
                    .actions
                    .firstOrNull {
                        it is NotificationAction.Tap && it.override != null
                    } as? NotificationAction.Tap

                val tapAction = notificationActionCreator.create(
                    notification = systemNotification,
                    action = overrideTap?.override ?: NotificationAction.Tap(),
                )
                setContentIntent(tapAction.pendingIntent)

                setNotificationStyle(notification = systemNotification)

                val actionsWithoutTap = actions.filterNot { it is NotificationAction.Tap }
                if (actionsWithoutTap.isNotEmpty()) {
                    for (action in actionsWithoutTap) {
                        val notificationAction = notificationActionCreator
                            .create(notification = systemNotification, action)

                        addAction(
                            /* icon = */
                            notificationAction.icon ?: 0,
                            /* title = */
                            notificationAction.title,
                            /* intent = */
                            notificationAction.pendingIntent,
                        )
                    }
                }
            }
            .build()
    }

    /** A fresh public builder cannot inherit private ticker, account, style, avatar or actions. */
    private fun SystemNotification.createPublicVersion(): Notification? {
        val count = when (this) {
            is MailNotification.NewMailSingleMail -> 1
            is MailNotification.NewMailSummaryMail -> newMessageCount
            else -> null
        }
        val publicTitle = if (count != null) {
            applicationContext.resources.getQuantityString(
                NotificationResources.plurals.email_notification_notification_new_messages_title,
                count,
                count,
            )
        } else {
            asLockscreenNotification()?.notification?.title ?: return null
        }
        return NotificationCompat.Builder(applicationContext, channel.id)
            .setSmallIcon(checkNotNull(icon.systemNotificationIcon))
            .setContentTitle(publicTitle)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .apply {
                if (count != null) {
                    setNumber(count)
                    setCategory(NotificationCompat.CATEGORY_EMAIL)
                }
            }
            .build()
    }

    private fun NotificationCompat.Builder.setNotificationStyle(
        notification: SystemNotification,
    ) {
        when (val style = notification.systemNotificationStyle) {
            is SystemNotificationStyle.BigTextStyle -> setStyle(
                NotificationCompat.BigTextStyle().bigText(style.text),
            )

            is SystemNotificationStyle.InboxStyle -> {
                val inboxStyle = NotificationCompat.InboxStyle()
                    .setBigContentTitle(style.bigContentTitle)
                    .setSummaryText(style.summary)

                style.lines.forEach(inboxStyle::addLine)

                setStyle(inboxStyle)
            }

            SystemNotificationStyle.Undefined -> Unit
        }
    }
}
