package app.smallthings.email.android.provider

import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider

class TbAppIconNotificationProvider : NotificationIconResourceProvider {
    override val pushNotificationIcon: Int
        get() = app.smallthings.email.compat.core.ui.legacy.theme2.email.R.drawable.ic_logo_email_white
}
