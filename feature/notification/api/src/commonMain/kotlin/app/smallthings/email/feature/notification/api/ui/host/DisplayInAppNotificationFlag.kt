package app.smallthings.email.feature.notification.api.ui.host

import kotlinx.collections.immutable.toPersistentSet

enum class DisplayInAppNotificationFlag {
    BannerGlobalNotifications,
    BannerInlineNotifications,
    SnackbarNotifications,
    ;

    companion object {
        val AllNotifications = DisplayInAppNotificationFlag.entries.toPersistentSet()
    }
}
