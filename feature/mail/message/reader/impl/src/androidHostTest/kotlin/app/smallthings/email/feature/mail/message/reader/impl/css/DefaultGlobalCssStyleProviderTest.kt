package app.smallthings.email.feature.mail.message.reader.impl.css

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import kotlin.test.Test
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider

class DefaultGlobalCssStyleProviderTest {

    @Test
    fun `style should set main content box sizing to border box`() {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        val style = testSubject.create(createHtmlSettings()).style

        // Assert
        assertThat(style).contains("box-sizing: border-box")
    }

    @Test
    fun `preview keeps full width and padding while the reader uses the available inline size`() {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        val style = testSubject.create(createHtmlSettings()).style
        val shared = style.substringAfter("  .root.main-content {").substringBefore("}")
        val preview = style.substringAfter(":where(html:not([data-email-reader])) .root.main-content {").substringBefore("}")

        // Assert
        assertThat(shared).doesNotContain("width:")
        assertThat(shared).doesNotContain("padding:")
        assertThat(preview).contains("width: 100%")
        assertThat(preview).contains("padding: 0 8px")
    }

    @Test
    fun `style should preserve pre wrapping`() {
        // Arrange
        val testSubject = createTestSubject()

        // Act
        val style = testSubject.create(createHtmlSettings()).style

        // Assert
        assertThat(style).contains("white-space: pre-wrap")
    }

    private fun createTestSubject(): DefaultGlobalCssStyleProvider.Factory {
        return DefaultGlobalCssStyleProvider.Factory(
            cssClassNameProvider = FakeCssClassNameProvider,
            cssVariableNameProvider = FakeCssVariableNameProvider,
        )
    }

    private fun createHtmlSettings(): HtmlSettings {
        return HtmlSettings(
            useDarkMode = false,
            useFixedWidthFont = false,
        )
    }

    private object FakeCssClassNameProvider : CssClassNameProvider {
        override val defaultNamespaceClassName = "default-namespace"
        override val rootClassName = "root"
        override val mainContentClassName = "main-content"
        override val plainTextMessagePreClassName = "plain-text-message-pre"
        override val signatureClassName = "signature"
    }

    private object FakeCssVariableNameProvider : CssVariableNameProvider {
        override val blockquoteDefaultBorderLeftColor = "--blockquote-default-border-left-color"
    }
}
