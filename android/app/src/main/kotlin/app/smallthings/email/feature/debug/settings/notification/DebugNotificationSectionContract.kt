package app.smallthings.email.feature.debug.settings.notification

import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.content.AppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import kotlin.reflect.KClass
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal interface DebugNotificationSectionContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val accounts: ImmutableList<AccountProfile> = persistentListOf(),
        val selectedAccount: AccountProfile? = null,
        val notificationStatusLog: ImmutableList<String> = persistentListOf("Ready to send notification"),
        val selectedSystemNotificationType: KClass<out Notification>? = null,
        val selectedInAppNotificationType: KClass<out Notification>? = null,
        val folderName: String? = null,
        val singleNotificationData: MailSingleNotificationData = MailSingleNotificationData.Undefined,
        val systemNotificationTypes: ImmutableList<KClass<out Notification>> = persistentListOf(),
        val inAppNotificationTypes: ImmutableList<KClass<out Notification>> = persistentListOf(),
    ) {
        data class MailSingleNotificationData(
            val sender: String = "",
            val subject: String = "",
            val summary: String = "",
            val preview: String = "",
        ) {
            companion object {
                val Undefined = MailSingleNotificationData()
            }
        }
    }

    sealed interface Event {
        data class SelectAccount(val account: AccountProfile) : Event
        data class SelectNotificationType(val notificationType: KClass<out Notification>) : Event
        data object TriggerSystemNotification : Event
        data object TriggerInAppNotification : Event
        data class OnSenderChange(val sender: String) : Event
        data class OnSubjectChange(val subject: String) : Event
        data class OnSummaryChange(val summary: String) : Event
        data class OnPreviewChange(val preview: String) : Event
        data object ClearStatusLog : Event
    }

    sealed interface Effect
}

class PushIconTestNotification(
    pushIcon: Int,
    override val accountId: AccountId? = null,
) : AppNotification(), SystemNotification {
    override val title: String = "Push Icon Test"
    override val contentText: String = "Verifying NotificationIconResourceProvider"
    override val severity: NotificationSeverity = NotificationSeverity.Information
    override val channel: NotificationChannel = NotificationChannel.PushService
    override val icon: NotificationIcon = NotificationIcon(systemNotificationIcon = pushIcon)
}
