package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount

object NotificationGroupKeys {
    private const val NOTIFICATION_GROUP_KEY_PREFIX = "newMailNotifications-"

    fun getGroupKey(account: LegacyAccount): String {
        return NOTIFICATION_GROUP_KEY_PREFIX + account.accountNumber
    }
}
