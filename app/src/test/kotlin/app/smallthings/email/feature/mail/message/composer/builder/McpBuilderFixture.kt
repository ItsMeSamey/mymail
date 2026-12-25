package app.smallthings.email.legacy.message

import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.helper.toCrLf
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.BoundaryGenerator
import app.smallthings.email.legacy.mail.internet.MessageIdGenerator
import app.smallthings.email.legacy.notification.FakePlatformConfigProvider
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Test

/** Same-package bridge to the existing test constructor; actual builder and MIME code. */
fun mcpBuilderFixture(settings: GeneralSettingsManager, resources: CoreResourceProvider): MessageBuilder =
    SimpleMessageBuilder(MessageIdGenerator.getInstance(), BoundaryGenerator.getInstance(), resources, settings) { it }

class IdentityHeaderParserTest : RobolectricTest() {
    @Test
    fun `every ABI slot corresponds to its encoded key`() {
        val fields = IdentityField.values()
        val result = IdentityHeaderParser.parse(fields.joinToString("&", prefix = "!") { "${it.value()}=${it.ordinal}" })
        for (field in fields) assertThat(result).contains(field, field.ordinal.toString())
    }

    @Test
    fun `legacy draft fields and empty separators`() {
        val result = IdentityHeaderParser.parse("MTI=::c2ln:TmFtZQ==:YUBi:U0hPVw==")
        assertThat(result).contains(IdentityField.LENGTH, "12")
        assertThat(result).contains(IdentityField.SIGNATURE, "sig")
        assertThat(result).contains(IdentityField.NAME, "Name")
        assertThat(result).contains(IdentityField.EMAIL, "a@b")
        assertThat(result).contains(IdentityField.QUOTED_TEXT_MODE, "SHOW")
    }

    @Test
    fun `retain first value and raw numbers across folded escapes`() {
        val result = IdentityHeaderParser.parse("!n=a%2\r\n Bb+c&n=other&l=invalid")
        assertThat(result).contains(IdentityField.NAME, "a+b c")
        assertThat(result).contains(IdentityField.LENGTH, "invalid")
    }

    @Test
    fun `folded header value`() {
        val input = """
            |!l=10&o=0&qs=PREFIX&f=TEXT&s=aaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
            | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&p=0&q=NONE
        """.trimMargin().toCrLf()

        val result = IdentityHeaderParser.parse(input)

        assertThat(result).contains(IdentityField.SIGNATURE, "a".repeat(1000))
    }
}

/**
 * Exercises the HTML signature short-circuit added for the HTML signature feature.
 *
 * The existing parameterized [TextBodyBuilderTest] covers the plain-text signature
 * path; these cases cover HTML signatures and the sanitizer boundary.
 */
class TextBodyBuilderHtmlSignatureTest {

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `buildTextHtml should embed signature when signature is html`() {
        // Arrange
        // language=html
        val htmlSignature = """<p>Sent from <b>Email</b></p>"""
        val testSubject = createTestSubject(signature = htmlSignature, signatureIsHtml = true)

        // Act
        val result = testSubject.buildTextHtml().rawText

        // Assert
        // The <b> tag is preserved. It would have been escaped to &lt;b&gt; if we had
        // gone through HtmlConverter.textToHtmlFragment().
        // language=html
        assertThat(result).contains("<b>Email</b>")
        assertThat(result).doesNotContain("&lt;b&gt;")
    }

    @Test
    fun `buildTextHtml should use sanitized signature when signature is html`() {
        // Arrange
        // language=html
        val htmlSignature = """<p>Hi</p><script>alert('xss')</script>"""
        // language=html
        val sanitizedSignature = "<p>Hi</p>"
        val testSubject = createTestSubject(
            signature = htmlSignature,
            signatureIsHtml = true,
            sanitizedSignature = sanitizedSignature,
        )

        // Act
        val result = testSubject.buildTextHtml().rawText

        // Assert
        assertThat(result).contains(sanitizedSignature)
        assertThat(result).doesNotContain("<script>")
        assertThat(result).doesNotContain("alert")
    }

    @Test
    fun `buildTextPlain should convert signature to plain text when signature is html`() {
        // Arrange
        // language=html
        // language=html
        val htmlSignature = """<p>Sent from <b>Email</b></p>"""
        val testSubject = createTestSubject(signature = htmlSignature, signatureIsHtml = true)

        // Act
        val result = testSubject.buildTextPlain().rawText

        // Assert
        // The HTML tags should be stripped for the plain-text path.
        assertThat(result).contains("Sent from Email")
        assertThat(result).doesNotContain("<b>")
        assertThat(result).doesNotContain("<p>")
    }

    @Test
    fun `buildTextHtml should convert signature to html when signature is plain text`() {
        // Arrange
        val plainSignature = "-- \r\nAlice"
        val testSubject = createTestSubject(signature = plainSignature, signatureIsHtml = false)

        // Act
        val result = testSubject.buildTextHtml().rawText

        // Assert
        // The plain-text path wraps the signature in a k9mail-signature div.
        assertThat(result).contains("k9mail-signature")
    }

    private fun createTestSubject(
        signature: String,
        signatureIsHtml: Boolean,
        messageContent: String = MESSAGE_CONTENT,
        sanitizedSignature: String = signature,
    ): TextBodyBuilder {
        return TextBodyBuilder(
            messageContent, null, null, signature, signatureIsHtml, false, false, false,
            FakeGeneralSettingsManager(), FakeHtmlSignatureSanitizer(sanitizedSignature),
        )
    }

    private companion object {
        const val MESSAGE_CONTENT = "hello"
    }
}

private class FakeHtmlSignatureSanitizer(
    private val sanitizedSignature: String,
) : HtmlSignatureSanitizer {
    override fun sanitize(html: String): String = sanitizedSignature
}

private class FakeGeneralSettingsManager(
    private var generalSettings: GeneralSettings = GeneralSettings(
        platformConfigProvider = FakePlatformConfigProvider(),
    ),
) : GeneralSettingsManager {
    @Deprecated("Use PreferenceManager<GeneralSettings>.getConfig() instead")
    override fun getSettings(): GeneralSettings = generalSettings

    @Deprecated("Use PreferenceManager<GeneralSettings>.getConfigFlow() instead")
    override fun getSettingsFlow(): Flow<GeneralSettings> = error("Not implemented")

    override fun save(config: GeneralSettings) {
        generalSettings = config
    }

    override fun getConfig(): GeneralSettings = generalSettings

    override fun getConfigFlow(): Flow<GeneralSettings> = error("Not implemented")
}
