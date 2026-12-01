package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider

class TestNotificationIconResourceProvider(
    override val pushNotificationIcon: Int = 9999,
) : NotificationIconResourceProvider
