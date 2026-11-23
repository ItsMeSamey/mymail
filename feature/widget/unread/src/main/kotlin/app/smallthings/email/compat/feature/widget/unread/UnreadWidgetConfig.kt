package app.smallthings.email.compat.feature.widget.unread

interface UnreadWidgetConfig {
    val providerClass: Class<out BaseUnreadWidgetProvider>
}
