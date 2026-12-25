package app.smallthings.email.legacy.mail.internet

import assertk.Assert
import assertk.all
import assertk.assertThat
import assertk.assertions.each
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.length
import assertk.fail
import com.ibm.icu.charset.CharsetProviderICU
import java.nio.charset.Charset
import java.nio.charset.spi.CharsetProvider
import kotlin.test.Test

class MimeHeaderEncoderTest {
    @Test
    fun `short subject containing only ASCII characters should not be encoded`() {
        val result = MimeHeaderEncoder.encode(name = "Subject", value = "Hello World!")

        assertThat(result).isEqualTo("Hello World!")
    }

    @Test
    fun `short subject containing non-ASCII characters should be encoded`() {
        val result = MimeHeaderEncoder.encode(name = "Subject", value = "Gänseblümchen")

        assertThat(result).isEqualTo("=?UTF-8?Q?G=C3=A4nsebl=C3=BCmchen?=")
    }

    @Test
    fun `subject with recommended line length should not be folded`() {
        val subject = "a".repeat(RECOMMENDED_MAX_LINE_LENGTH - "Subject: ".length)

        val result = MimeHeaderEncoder.encode(name = "Subject", value = subject)

        assertThat(result).isEqualTo(subject)
    }

    @Test
    fun `subject exceeding recommended line length should be folded`() {
        val subject = "a".repeat(34) + " " + "a".repeat(35)

        val result = MimeHeaderEncoder.encode(name = "Subject", value = subject)

        assertThat(result).all {
            transform { it.lines() }.each {
                it.length().isLessThanOrEqualTo(RECOMMENDED_MAX_LINE_LENGTH)
            }
            isValidHeader(name = "Subject")
            decodesTo(subject)
        }
    }

    @Test
    fun `subject exceeding maximum line length should be encoded`() {
        val subject = "a".repeat(999)

        val result = MimeHeaderEncoder.encode(name = "Subject", value = subject)

        assertThat(result).all {
            isValidHeader(name = "Subject")
            decodesTo(subject)
        }
    }

    @Test
    fun singleNonAsciiCharacter() {
        val result = MimeHeaderEncoder.encode("Subject", "123456789Ä")

        assertThat(result).isEqualTo("=?UTF-8?Q?123456789=C3=84?=")
    }

    @Test
    fun onlyNonAsciiCharacters() {
        val result = MimeHeaderEncoder.encode("Subject", "ÄÖÜÄÖÜÄÖÜÄ")

        assertThat(result).isEqualTo("=?UTF-8?B?w4TDlsOcw4TDlsOcw4TDlsOcw4Q=?=")
    }

    @Test
    fun nonAsciiCharactersThatNeedToBeEncodedAsMultipleEncodedWords() {
        val result = MimeHeaderEncoder.encode(
            "Subject",
            "Re: \uD83D\uDC15\uD83D\uDC36\uD83D\uDC29\uD83D\uDC08\uD83D\uDC31\uD83D\uDC00\uD83D\uDC01\uD83D\uDC2D" +
                "\uD83D\uDC39\uD83D\uDC22\uD83D\uDC07\uD83D\uDC30\uD83D\uDC13\uD83D\uDC14\uD83D\uDC23\uD83D\uDC24" +
                "\uD83D\uDC25\uD83D\uDC26\uD83D\uDC0F\uD83D\uDC11\uD83D\uDC10",
        )

        assertThat(result).isEqualTo(
            "=?UTF-8?B?UmU6IPCfkJXwn5C28J+QqfCfkIjwn5Cx8J+QgPCfkIHwn5Ct8J+QuQ==?=\r\n " +
                "=?UTF-8?B?8J+QovCfkIfwn5Cw8J+Qk/CfkJTwn5Cj?=\r\n " +
                "=?UTF-8?B?8J+QpPCfkKXwn5Cm8J+Qj/CfkJHwn5CQ?=",
        )
    }

    private fun Assert<String>.isValidHeader(name: String) = given { value ->
        try {
            MimeHeaderChecker.checkHeader(name, value)
        } catch (e: MimeHeaderParserException) {
            fail(AssertionError("Not a valid RFC5322 header", e))
        }
    }

    private fun Assert<String>.decodesTo(expected: String) = given { value ->
        assertThat(MimeUtility.unfoldAndDecode(value)).isEqualTo(expected)
    }
}

/**
 * CharsetProvider that adds the "ISO-2022-JP-TEST" charset.
 *
 * The "ISO-2022-JP" decoder on the JVM is more lenient than the ICU4J decoder that is used on Android. For tests we
 * use the ICU4J implementation that is also used on Android.
 */
class TestCharsetProvider : CharsetProvider() {
    private val icuCharsetProvider = CharsetProviderICU()
    private val charset = icuCharsetProvider.charsetForName("ISO-2022-JP")

    override fun charsets(): Iterator<Charset> {
        return listOf(charset).iterator()
    }

    override fun charsetForName(charsetName: String?): Charset? {
        return if (charsetName?.equals("ISO-2022-JP-TEST", ignoreCase = true) == true) {
            charset
        } else {
            null
        }
    }
}
