package app.smallthings.email.compat.feature.widget.message.list

interface MessageListWidgetConfig {
    val providerClasses: List<Class<out BaseMessageListWidgetProvider>>
}
