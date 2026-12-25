package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.testing.crlf
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AddressHeaderBuilderTest {

    @Test
    fun createHeaderValue_withSingleAddress() {
        val addresses = arrayOf(Address("test@domain.example"))

        val headerValue = AddressHeaderBuilder.createHeaderValue(addresses)

        assertThat(headerValue).isEqualTo("test@domain.example")
    }

    @Test
    fun createHeaderValue_withTwoAddressesThatFitOnSingleLine() {
        val addresses = arrayOf(
            Address("one@domain.example"),
            Address("two@domain.example"),
        )

        val headerValue = AddressHeaderBuilder.createHeaderValue(addresses)

        assertThat(headerValue).isEqualTo("one@domain.example, two@domain.example")
    }

    @Test
    fun createHeaderValue_withMultipleAddressesThatNeedWrapping() {
        val addresses = arrayOf(
            Address("one@domain.example", "Person One"),
            Address("two+because.i.can@this.is.quite.some.domain.example", "Person \"Long Email Address\" Two"),
            Address("three@domain.example", "Person Three"),
            Address("four@domain.example", "Person Four"),
            Address("five@domain.example", "Person Five"),
        )

        val headerValue = AddressHeaderBuilder.createHeaderValue(addresses)

        assertThat(headerValue).isEqualTo(
            """
            |Person One <one@domain.example>,
            | "Person \"Long Email Address\" Two" <two+because.i.can@this.is.quite.some.domain.example>,
            | Person Three <three@domain.example>, Person Four <four@domain.example>,
            | Person Five <five@domain.example>
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun createHeaderValue_withoutAddresses_shouldThrow() {
        assertFailure {
            AddressHeaderBuilder.createHeaderValue(emptyArray())
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("addresses must not be empty")
    }
}

class FormatFlowedHelperTest {
    private fun header(delSp: Boolean) = if (delSp) "text/plain; format=flowed; delsp=yes" else "text/plain; format=flowed"

    @Test
    fun `the Android adapter agrees with the portable flowed reader`() {
        fun lines(s: String) = s.replace("\\r\\n", "\r\n")
        checkNotNull(javaClass.getResourceAsStream("/mime/flowed.tsv")).bufferedReader().useLines { cases ->
            cases.forEach { row ->
                val (name, delSp, wire, expected) = row.split('\t')
                assertEquals(name, lines(expected), FlowedMessageUtils.deflow(lines(wire), header(delSp.toBooleanStrict())))
            }
        }
    }

    @Test
    fun `plain single line returns its original string`() {
        val text = "Café 🍜 with an interior\rcharacter"
        for (delSp in listOf(false, true)) {
            assertSame(text, FlowedMessageUtils.deflow(text, header(delSp)))
            assertEquals(if (delSp) text else "$text ", FlowedMessageUtils.deflow("$text ", header(delSp)))
            assertEquals(text, FlowedMessageUtils.deflow("$text\r", header(delSp)))
        }
    }

    @Test
    fun `only a plain flowed part reconstructs lines`() {
        val text = "A \r\nB"
        for (header in listOf(null, "text/plain", "text/plain; delsp=yes", "text/html; format=flowed",
            "text/html; format=flowed; delsp=yes", "text/plain; format=fixed")) {
            assertSame(text, FlowedMessageUtils.deflow(text, header))
        }
        assertEquals("A B", FlowedMessageUtils.deflow(text, "text/plain; format=flowed"))
        assertEquals("AB", FlowedMessageUtils.deflow(text, "TEXT/PLAIN; FORMAT=\"Flowed\"; DelSp=YES"))
    }
}

class MessageIdGeneratorTest {
    private val messageIdGenerator = MessageIdGenerator(
        object : UuidGenerator {
            override fun randomUuid() = "00000000-0000-4000-0000-000000000000"
        },
    )

    @Test
    fun generateMessageId_withFromAndReplyToAddress() {
        val message = MimeMessage().apply {
            setFrom(Address("alice@example.org"))
            replyTo = Address.parse("bob@example.com")
        }

        val result = messageIdGenerator.generateMessageId(message)

        assertThat(result).isEqualTo("<00000000-0000-4000-0000-000000000000@example.org>")
    }

    @Test
    fun generateMessageId_withReplyToAddress() {
        val message = MimeMessage().apply {
            replyTo = Address.parse("bob@example.com")
        }

        val result = messageIdGenerator.generateMessageId(message)

        assertThat(result).isEqualTo("<00000000-0000-4000-0000-000000000000@example.com>")
    }

    @Test
    fun generateMessageId_withoutRelevantHeaders() {
        val message = MimeMessage()

        val result = messageIdGenerator.generateMessageId(message)

        assertThat(result).isEqualTo("<00000000-0000-4000-0000-000000000000@email.invalid>")
    }
}

class MimeHeaderCheckerTest {
    @Test
    fun emptyValue() {
        assertValidHeader("Subject: ")
    }

    @Test
    fun blankValue() {
        assertValidHeader("Subject:  ")
    }

    @Test
    fun textEndingInSpace() {
        assertValidHeader("Subject: Text ")
    }

    @Test
    fun textContainingSpaces() {
        assertValidHeader("Subject: Text containing spaces")
    }

    @Test
    fun allVisibleCharacters() {
        val text = (33..126).map { it.toChar() }.joinToString("")
        assertValidHeader("Subject: $text")
    }

    @Test
    fun blankFirstLine() {
        assertValidHeader("Subject: \r\n Two")
    }

    @Test
    fun twoLines() {
        assertValidHeader("Subject: One\r\n Two")
    }

    @Test
    fun threeLines() {
        assertValidHeader("Subject: One\r\n Two\r\n Three")
    }

    @Test
    fun secondLineStartingWithTab() {
        assertValidHeader("Subject: One\r\n\tTwo")
    }

    @Test
    fun secondLineStartingWithMultipleWhitespace() {
        assertValidHeader("Subject: One\r\n \t Two")
    }

    @Test
    fun singleLineAtMaximumLineLength() {
        val test = 4
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - test - COLON_PLUS_SPACE_LENGTH)
        assertValidHeader("Test: $longText")
    }

    @Test
    fun firstLineAtMaximumLineLength() {
        val test = 4
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - test - COLON_PLUS_SPACE_LENGTH)
        assertValidHeader("Test: $longText\r\n Text")
    }

    @Test
    fun middleLineAtMaximumLineLength() {
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - SPACE_LENGTH)
        assertValidHeader("Test: One\r\n $longText\r\n Three")
    }

    @Test
    fun lastLineAtMaximumLineLength() {
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - SPACE_LENGTH)
        assertValidHeader("Test: One\r\n $longText")
    }

    @Test
    fun colonInHeaderName() {
        assertInvalidHeader("Header:Name: Text")
    }

    @Test
    fun nonAsciiCharacterInHeaderName() {
        assertInvalidHeader("Sübject: Text")
    }

    @Test
    fun headerNameExceedingLineLimit() {
        val longName = "x".repeat(MAXIMUM_LINE_LENGTH - COLON_PLUS_SPACE_LENGTH + 1)
        assertInvalidHeader("$longName: ")
    }

    @Test
    fun nonAsciiCharacter() {
        assertInvalidHeader("Subject: ö")
    }

    @Test
    fun nonVisibleCharacter() {
        assertInvalidHeader("Subject: \u0007")
    }

    @Test
    fun endingInCR() {
        assertInvalidHeader("Subject: Text\r")
    }

    @Test
    fun endingInLF() {
        assertInvalidHeader("Subject: Text\n")
    }

    @Test
    fun endingInCRLF() {
        assertInvalidHeader("Subject: Text\r\n")
    }

    @Test
    fun lineBreakNotFollowedByWhitespace() {
        assertInvalidHeader("Subject: One\r\nTwo")
    }

    @Test
    fun singleCR() {
        assertInvalidHeader("Subject: One\rTwo")
    }

    @Test
    fun singleCrFollowedByWhitespace() {
        assertInvalidHeader("Subject: One\r Two")
    }

    @Test
    fun consecutiveCRs() {
        assertInvalidHeader("Subject: \r\r\n Two")
    }

    @Test
    fun singleLF() {
        assertInvalidHeader("Subject: One\nTwo")
    }

    @Test
    fun singleLfFollowedByWhitespace() {
        assertInvalidHeader("Subject: One\n Two")
    }

    @Test
    fun consecutiveLFs() {
        assertInvalidHeader("Subject: \r\n\n Two")
    }

    @Test
    fun consecutiveLineBreaks() {
        assertInvalidHeader("Subject: One\r\n\r\n Two")
    }

    @Test
    fun blankMiddleLine() {
        assertInvalidHeader("Subject: One\r\n \r\n Two")
    }

    @Test
    fun endsWithBlankLine() {
        assertInvalidHeader("Subject: One\r\n ")
    }

    @Test
    fun singleLineExceedingLineLength() {
        val test = 4

        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - test - COLON_PLUS_SPACE_LENGTH + 1)
        assertInvalidHeader("Test: $longText")
    }

    @Test
    fun firstLineExceedingLineLength() {
        val test = 4
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - test - COLON_PLUS_SPACE_LENGTH + 1)
        assertInvalidHeader("Test: $longText\r\n Text")
    }

    @Test
    fun middleLineExceedingLineLength() {
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - SPACE_LENGTH + 1)
        assertInvalidHeader("Test: One\r\n $longText\r\n Three")
    }

    @Test
    fun lastLineExceedingLineLength() {
        val longText = "x".repeat(MAXIMUM_LINE_LENGTH - SPACE_LENGTH + 1)
        assertInvalidHeader("Test: One\r\n $longText")
    }

    private fun assertValidHeader(header: String) {
        val (name, value) = header.split(": ", limit = 2)

        MimeHeaderChecker.checkHeader(name, value)
    }

    private fun assertInvalidHeader(header: String) {
        val (name, value) = header.split(": ", limit = 2)

        assertFailure {
            MimeHeaderChecker.checkHeader(name, value)
        }.isInstanceOf<MimeHeaderParserException>()
    }

    private companion object {
        private const val MAXIMUM_LINE_LENGTH = 998
        private const val COLON_PLUS_SPACE_LENGTH = 2
        private const val SPACE_LENGTH = 1
    }
}

class MimeMessageUtf8HeaderTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        BinaryTempFileBody.setTempDirectory(tempFolder.root)
    }

    @Test
    fun oversizedReplyParentDoesNotCrashOrLeaveStaleReferences() {
        val message = MimeMessage()
        val parent = "<" + "a".repeat(982) + "@p>"
        message.setInReplyTo(parent)
        message.setReferences("<root@id>")
        assertThat(message.references.single()).isEqualTo("<root@id>")
        message.setReferences(parent)
        assertThat(message.references.isNullOrEmpty()).isEqualTo(true)
        assertThat(message.getHeader("In-Reply-To").single()).isEqualTo(parent)
    }

    @Test
    fun `parse should preserve UTF-8 attachment filename`() {
        // Arrange
        val expectedFilename = "Wspaniały świat.mp3"
        val messageData =
            """
            Content-Type: audio/mpeg
            Content-Disposition: attachment; filename="$expectedFilename"

            attachment content
            """.trimIndent()

        // Act
        val testSubject = MimeMessage.parseMimeMessage(
            ByteArrayInputStream(messageData.toByteArray(Charsets.UTF_8)),
            false,
        )
        val filename = MimeUtility.getHeaderParameter(testSubject.disposition, "filename")

        // Assert
        assertThat(filename).isEqualTo(expectedFilename)
    }
}

class MimeParameterDecoderTest {
    @Test
    fun rfc2045_example1() {
        val mimeValue = MimeParameterDecoder.decode("text/plain; charset=us-ascii (Plain text)")

        assertThat(mimeValue.value).isEqualTo("text/plain")
        assertThat(mimeValue.parameters).containsOnly("charset" to "us-ascii")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2045_example2() {
        val mimeValue = MimeParameterDecoder.decode("text/plain; charset=\"us-ascii\"")

        assertThat(mimeValue.value).isEqualTo("text/plain")
        assertThat(mimeValue.parameters).containsOnly("charset" to "us-ascii")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2231_example1() {
        val mimeValue = MimeParameterDecoder.decode(
            "message/external-body; access-type=URL;\r\n" +
                " URL*0=\"ftp://\";\r\n" +
                " URL*1=\"cs.utk.edu/pub/moore/bulk-mailer/bulk-mailer.tar\"",
        )

        assertThat(mimeValue.value).isEqualTo("message/external-body")
        assertThat(mimeValue.parameters).containsOnly(
            "url" to "ftp://cs.utk.edu/pub/moore/bulk-mailer/bulk-mailer.tar",
            "access-type" to "URL",
        )
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2231_example2() {
        val mimeValue = MimeParameterDecoder.decode(
            "message/external-body; access-type=URL;\r\n" +
                " URL=\"ftp://cs.utk.edu/pub/moore/bulk-mailer/bulk-mailer.tar\"",
        )

        assertThat(mimeValue.value).isEqualTo("message/external-body")
        assertThat(mimeValue.parameters).containsOnly(
            "access-type" to "URL",
            "url" to "ftp://cs.utk.edu/pub/moore/bulk-mailer/bulk-mailer.tar",
        )
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2231_example3() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*=us-ascii'en-us'This%20is%20%2A%2A%2Afun%2A%2A%2A",
        )

        assertThat(mimeValue.value).isEqualTo("application/x-stuff")
        assertThat(mimeValue.parameters).containsOnly("name" to "This is ***fun***")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2231_example4() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*0*=us-ascii'en'This%20is%20even%20more%20;\r\n" +
                " name*1*=%2A%2A%2Afun%2A%2A%2A%20;\r\n" +
                " name*2=\"isn't it!\"",
        )

        assertThat(mimeValue.value).isEqualTo("application/x-stuff")
        assertThat(mimeValue.parameters).containsOnly("name" to "This is even more ***fun*** isn't it!")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun multiple_sections_out_of_order() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*2=\"[three]\";\r\n" +
                " name*1=\"[two]\";\r\n" +
                " name*0=\"[one]\"",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "[one][two][three]")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun multiple_sections_differently_cased() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*0=\"[one]\";\r\n" +
                " NAME*1=\"[two]\";\r\n" +
                " nAmE*2=\"[three]\"",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "[one][two][three]")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun multiple_sections_switching_between_extended_and_regular_value() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*0*=utf-8'en'%5Bone%5D;\r\n" +
                " name*1*=%5btwo%5d;\r\n" +
                " name*2=\"[three]\";\r\n" +
                " name*3*=%5Bfour%5D;\r\n" +
                " name*4=\"[five]\";\r\n" +
                " name*5=six",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "[one][two][three][four][five]six")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2045_and_rfc2231_style_parameters_should_use_rfc2231() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name=\"filename.ext\";\r\n" +
                " name*=utf-8''filen%C3%A4me.ext",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "filenäme.ext")
        assertThat(mimeValue.ignoredParameters).containsOnly("name" to "filename.ext")
    }

    @Test
    fun duplicate_parameter_names() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name=one;\r\n" +
                " extra=something;\r\n" +
                " name=two",
        )

        assertThat(mimeValue.parameters).containsOnly("extra" to "something")
        assertThat(mimeValue.ignoredParameters).containsOnly("name" to "one", "name" to "two")
    }

    @Test
    fun duplicate_parameter_names_differing_in_case() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name=one;\r\n" +
                " extra=something;\r\n" +
                " NAME=two",
        )

        assertThat(mimeValue.parameters).containsOnly("extra" to "something")
        assertThat(mimeValue.ignoredParameters).containsOnly("name" to "one", "name" to "two")
    }

    @Test
    fun name_only_parameter() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; parameter")

        assertThat(mimeValue.parserErrorIndex).isEqualTo(30)
        assertThat(mimeValue.parameters).isEmpty()
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun missing_parameter_value() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; parameter=")

        assertThat(mimeValue.parserErrorIndex).isEqualTo(31)
        assertThat(mimeValue.parameters).isEmpty()
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun comments_everywhere() {
        val mimeValue = MimeParameterDecoder.decode(
            "(comment)application(comment)/(comment)x-stuff" +
                "(comment);(comment)\r\n" +
                " (comment)name(comment)=(comment)one(comment);(comment)\r\n" +
                "  (comment) extra (comment) = (comment) something (comment)",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "one", "extra" to "something")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun iso8859_1_charset() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*=iso-8859-1''filen%E4me.ext")

        assertThat(mimeValue.parameters).containsOnly("name" to "filenäme.ext")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun missing_charset() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*=''filen%AAme.ext")

        assertThat(mimeValue.parameters).containsOnly("name" to "filen%AAme.ext")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun unknown_charset() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*=foobar''filen%AAme.ext")

        assertThat(mimeValue.parameters).containsOnly("name" to "filen%AAme.ext")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_missing() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name**=utf-8''filename")

        assertThat(mimeValue.parameters).containsOnly("name**" to "utf-8''filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_not_a_number() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*x*=filename")

        assertThat(mimeValue.parameters).containsOnly("name*x*" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_prefixed_with_plus() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*+0=filename")

        assertThat(mimeValue.parameters).containsOnly("name*+0" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_prefixed_with_minus() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*-0=filename")

        assertThat(mimeValue.parameters).containsOnly("name*-0" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_with_two_zeros() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*00=filename")

        assertThat(mimeValue.parameters).containsOnly("name*00" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_with_leading_zero() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*0=one;\r\n" +
                " name*01=two",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "one", "name*01" to "two")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_index_with_huge_number() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name*10000000000000000000=filename",
        )

        assertThat(mimeValue.parameters).containsOnly("name*10000000000000000000" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_parameter_name_with_additional_asterisk() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*0**=utf-8''filename")

        assertThat(mimeValue.parameters).containsOnly("name*0**" to "utf-8''filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_parameter_name_with_additional_text() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*0*x=utf-8''filename")

        assertThat(mimeValue.parameters).containsOnly("name*0*x" to "utf-8''filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_parameter_value_with_quoted_string() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*0*=\"utf-8''filename\"")

        assertThat(mimeValue.parameters).containsOnly("name*0*" to "utf-8''filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_initial_parameter_value_missing_single_quotes() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*0*=filename")

        assertThat(mimeValue.parameters).containsOnly("name*0*" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_initial_parameter_value_missing_second_single_quote() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*0*='")

        assertThat(mimeValue.parameters).containsOnly("name*0*" to "'")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_parameter_value_with_trailing_percent_sign() {
        val mimeValue = MimeParameterDecoder.decode("attachment; filename*=utf-8''file%")

        assertThat(mimeValue.parameters).containsOnly("filename*" to "utf-8''file%")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun extended_parameter_value_with_invalid_percent_encoding() {
        val mimeValue = MimeParameterDecoder.decode("attachment; filename*=UTF-8''f%oo.html")

        assertThat(mimeValue.parameters).containsOnly("filename*" to "UTF-8''f%oo.html")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun section_0_missing() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name*1=filename")

        assertThat(mimeValue.parameters).containsOnly("name*1" to "filename")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun semicolon_in_parameter_value() {
        val mimeValue = MimeParameterDecoder.decode("attachment; filename=\"Here's a semicolon;.txt\"")

        assertThat(mimeValue.parameters).containsOnly("filename" to "Here's a semicolon;.txt")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2047_encoded() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name=\"=?UTF-8?Q?filn=C3=A4me=2Eext?=\"",
        )

        assertThat(mimeValue.parameters).containsOnly("name" to "filnäme.ext")
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun rfc2047_encoded_multiple_lines() {
        val mimeValue = MimeParameterDecoder.decode(
            "application/x-stuff;\r\n" +
                " name=\"=?UTF-8?Q?File_name_that_is_so_long_it_likes_to_be_wrapped_i?=\r\n" +
                " =?UTF-8?Q?nto_multiple_lines=2E_Also_?=\r\n" +
                " =?UTF-8?Q?non-ASCII_characters=3A_=C3=A4=E2=82=AC=F0=9F=8C=9E?=\"",
        )

        assertThat(mimeValue.parameters).containsOnly(
            "name" to "File name that is so long it likes to be wrapped " +
                "into multiple lines. Also non-ASCII characters: ä€\uD83C\uDF1E",
        )
        assertThat(mimeValue.ignoredParameters).isEmpty()
    }

    @Test
    fun `UTF-8 data in header value`() {
        val mimeValue = MimeParameterDecoder.decode("application/x-stuff; name=\"filenäme.ext\"")

        assertThat(mimeValue.parameters).containsOnly("name" to "filenäme.ext")

        assertThat(mimeValue.ignoredParameters).isEmpty()
    }
}

class MimeParameterEncoderTest {
    @Test
    fun valueWithoutParameters() {
        val header = MimeParameterEncoder.encode("inline", emptyMap())

        assertThat(header).isEqualTo("inline")
    }

    @Test
    fun simpleParameterValue() {
        val header = MimeParameterEncoder.encode("attachment", mapOf("filename" to "kitten.png"))

        assertThat(header).isEqualTo(
            """
            |attachment;
            | filename=kitten.png
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun backslashesInParameterValue() {
        val header = MimeParameterEncoder.encode(
            "attachment",
            mapOf("filename" to "Important Document \\Confidential\\.pdf"),
        )

        assertThat(header).isEqualTo(
            """
            |attachment;
            | filename="Important Document \\Confidential\\.pdf"
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun nonAsciiCharactersInParameterValue() {
        val header = MimeParameterEncoder.encode("attachment", mapOf("filename" to "Übergrößenträger.dat"))

        assertThat(header).isEqualTo(
            """
            |attachment;
            | filename*=UTF-8''%C3%9Cbergr%C3%B6%C3%9Fentr%C3%A4ger.dat
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun longParameterValueWithAsciiOnlyCharacters() {
        val header = MimeParameterEncoder.encode(
            "attachment",
            mapOf(
                "filename" to "This file name is quite long and exceeds the recommended header line length " +
                    "of 78 characters.txt",
            ),
        )

        // For now this is encoded like parameters that contain non-ASCII characters. However we could use
        // continuations without character set encoding to make it look like this:
        //
        // attachment;
        //  filename*0="This file name is quite long and exceeds the recommended header";
        //  filename*1=" line length of 78 characters.txt"
        assertThat(header).isEqualTo(
            """
            |attachment;
            | filename*0*=UTF-8''This%20file%20name%20is%20quite%20long%20and%20exceeds%20;
            | filename*1*=the%20recommended%20header%20line%20length%20of%2078%20character;
            | filename*2*=s.txt
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun longParameterValueWithNonAsciiCharacters() {
        val header = MimeParameterEncoder.encode(
            "attachment",
            mapOf("filename" to "üüüüüüüüüüüüüüüüüüüüüü.txt", "size" to "54321"),
        )

        assertThat(header).isEqualTo(
            """
            |attachment;
            | filename*0*=UTF-8''%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC;
            | filename*1*=%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC%C3%BC;
            | filename*2*=%C3%BC%C3%BC%C3%BC.txt;
            | size=54321
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun parameterValueWithControlCharacter() {
        val header = MimeParameterEncoder.encode(
            "value",
            mapOf("something" to "foo\u0000bar"),
        )

        assertThat(header).isEqualTo(
            """
            |value;
            | something*=UTF-8''foo%00bar
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun mixedParameterValues() {
        val header = MimeParameterEncoder.encode(
            "value",
            mapOf(
                "token" to "foobar",
                "quoted" to "something containing spaces",
                "non-ascii" to "Grüße",
                "long" to "one~two~three~four~five~six~seven~eight~nine~ten~eleven~twelve~thirteen~fourteen~fifteen",
            ),
        )

        assertThat(header).isEqualTo(
            """
            |value;
            | token=foobar;
            | quoted="something containing spaces";
            | non-ascii*=UTF-8''Gr%C3%BC%C3%9Fe;
            | long*0*=UTF-8''one~two~three~four~five~six~seven~eight~nine~ten~eleven~twelv;
            | long*1*=e~thirteen~fourteen~fifteen
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun nonAttributeCharactersInParameterValue() {
        val header = MimeParameterEncoder.encode(
            "value",
            mapOf(
                "param1" to "*'%",
                "param2" to "=*'%",
                "param3" to "ü*'%",
            ),
        )

        assertThat(header).isEqualTo(
            """
            |value;
            | param1=*'%;
            | param2="=*'%";
            | param3*=UTF-8''%C3%BC%2A%27%25
            """.trimMargin().crlf(),
        )
    }

    @Test
    fun continuationsPreserveFirstSupplementaryCodePoint() {
        val value = "\uD800\uDC00".repeat(10)
        val encoded = MimeParameterEncoder.encode("attachment", mapOf("filename" to value))
        val payload = encoded.split(";\r\n ").drop(1).joinToString("") {
            it.substringAfter("*=").removePrefix("UTF-8''")
        }
        assertThat(payload).isEqualTo("%F0%90%80%80".repeat(10))
    }

    @Test(expected = UnsupportedOperationException::class)
    fun overlyLongParameterName_shouldThrow() {
        MimeParameterEncoder.encode(
            "attachment",
            mapOf("parameter_name_that_exceeds_the_line_length_recommendation_almost_on_its_own" to "foobar"),
        )
    }
}
