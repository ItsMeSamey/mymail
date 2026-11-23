package app.smallthings.email.core.common.mail.html

fun interface HtmlSettingsProvider {
    fun create(): HtmlSettings
}
