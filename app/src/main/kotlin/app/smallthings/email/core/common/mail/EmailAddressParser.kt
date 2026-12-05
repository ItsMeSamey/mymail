package app.smallthings.email.core.common.mail

internal class EmailAddressParser(private val input: String, private val config: EmailAddressParserConfig) {
    fun parse(): EmailAddress = MailboxNative.parse(input, config.nativeFlags)
}
