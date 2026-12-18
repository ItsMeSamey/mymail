package app.smallthings.email.legacy.message

import android.net.Uri
import assertk.Assert
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import app.smallthings.email.legacy.mail.internet.MimeHeaderChecker
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.android.testing.RobolectricTest
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.legacy.logging.Log
import org.junit.Before
import org.junit.Test

private const val IDENTITY_HEADER = "X-K9mail-Identity"

class IdentityHeaderBuilderTest : RobolectricTest() {
    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `valid unstructured header field value`() {
        val signature = "a".repeat(1000)

        val identityHeader = IdentityHeaderBuilder().build(
            TextBody("irrelevant"), null, 0, createIdentity(signatureUse = true), false, signature, true,
            SimpleMessageFormat.TEXT, null, QuoteStyle.PREFIX, QuotedTextMode.NONE, null,
        )

        assertThat(identityHeader.length).isGreaterThan(1000)
        assertIsValidHeader(identityHeader)
    }

    @Test
    fun `identity header without identity name`() {
        val identityHeader = IdentityHeaderBuilder().build(
            TextBody("irrelevant"), null, 0, createIdentity(email = "test@domain.example", name = null),
            true, null, false, SimpleMessageFormat.TEXT, null, QuoteStyle.PREFIX, QuotedTextMode.NONE, null,
        )

        assertThat(identityHeader).containsParameter(IdentityField.EMAIL, "test@domain.example")
        assertThat(identityHeader).containsParameter(IdentityField.NAME, "")
    }

    @Test
    fun `HTML signature format should survive identity header round trip`() {
        // Arrange
        val testSubject = IdentityHeaderBuilder()

        // Act
        val identityHeader = testSubject.build(
            TextBody("irrelevant"), null, 0, createIdentity(signatureUse = true, signatureIsHtml = true),
            false, "<strong>Signature</strong>", true, SimpleMessageFormat.HTML, null,
            QuoteStyle.PREFIX, QuotedTextMode.NONE, null,
        )
        val result = IdentityHeaderParser.parse(identityHeader)
        val signatureIsHtml = result[IdentityField.SIGNATURE_IS_HTML]

        // Assert
        assertThat(signatureIsHtml).isEqualTo("true")
    }

    @Test
    fun `legacy plain fallback counts primary UTF16 units not plain text or bytes`() {
        val header = IdentityHeaderBuilder().build(
            TextBody("A😀"), TextBody("b"), 3, createIdentity(), false, null, false,
            SimpleMessageFormat.HTML, null, QuoteStyle.PREFIX, QuotedTextMode.NONE, null,
        )
        val result = IdentityHeaderParser.parse(header)
        assertThat(result[IdentityField.PLAIN_LENGTH]).isEqualTo("3")
        assertThat(result[IdentityField.PLAIN_OFFSET]).isEqualTo("0")
        assertThat(result[IdentityField.CURSOR_POSITION]).isEqualTo("3")
    }

    private fun assertIsValidHeader(identityHeader: String) {
        try {
            MimeHeaderChecker.checkHeader(IDENTITY_HEADER, identityHeader)
        } catch (e: Exception) {
            println("$IDENTITY_HEADER: $identityHeader")
            throw e
        }
    }

    private fun createIdentity(
        description: String? = null,
        name: String? = null,
        email: String? = null,
        signature: String? = null,
        signatureUse: Boolean = false,
        signatureIsHtml: Boolean = false,
        replyTo: String? = null,
    ): Identity = Identity(
        description = description,
        name = name,
        email = email,
        signature = signature,
        signatureUse = signatureUse,
        signatureIsHtml = signatureIsHtml,
        replyTo = replyTo,
    )
}

private fun Assert<String>.containsParameter(identityField: IdentityField, value: String) = given { actual ->
    assertThat("&${unfold(actual)}&").contains("&${identityField.value()}=${Uri.encode(value)}&")
}

private fun unfold(headerValue: String): String {
    return headerValue.replace(Regex("\r?\n "), "")
}
