package app.smallthings.email.android.widget

import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetConfig
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider

class TbUnreadWidgetConfig : UnreadWidgetConfig {
    override val providerClass = UnreadWidgetProvider::class.java
}
