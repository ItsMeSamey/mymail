package app.smallthings.email.core.common.mail.html

data class HtmlSettings(
    val useDarkMode: Boolean,
)

fun interface HtmlSettingsProvider {
    fun create(): HtmlSettings
}
