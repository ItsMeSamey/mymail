package app.smallthings.email.compat.feature.widget.message.list

interface MessageListWidgetConfig {
    val providerClass: Class<out BaseMessageListWidgetProvider>
}
