package app.smallthings.email.compat.autodiscovery.autoconfig

import java.io.InputStream
import app.smallthings.email.core.common.mail.EmailAddress

/**
 * Parser for Email's Autoconfig file format.
 *
 * See [https://github.com/thunderbird/autoconfig](https://github.com/thunderbird/autoconfig)
 */
internal interface AutoconfigParser {
    fun parseSettings(inputStream: InputStream, email: EmailAddress): AutoconfigParserResult
}
