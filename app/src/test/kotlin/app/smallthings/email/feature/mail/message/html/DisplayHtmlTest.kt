package app.smallthings.email.legacy.message.html

import assertk.Assert
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.impl.css.GeneratedMessageCss
import org.jsoup.Jsoup
import org.junit.Test

class DisplayHtmlTest {
    val displayHtml = DisplayHtml(
        htmlSettings = HtmlSettings(useDarkMode = false),
        cssClassNameProvider = FakeCssClassNameProvider(),
        cssStyleProviders = listOf(),
    )

    @Test
    fun wrapMessageContent_addsViewportMetaElement() {
        val html = displayHtml.wrapMessageContent("Some text")

        assertThat(html).containsHtmlElement("head > meta[name=viewport]")
    }

    @Test
    fun wrapMessageContent_setsDirToAuto() {
        val html = displayHtml.wrapMessageContent("Some text")

        assertThat(html).containsHtmlElement("html[dir=auto]")
    }

    @Test
    fun generatedPlainTextUsesThePlatformSansSerifInBothThemes() {
        val classes = FakeCssClassNameProvider(plainTextMessagePreClassName = "generated-plain")
        val factories = listOf(
            GeneratedMessageCss.Factory(classes),
        )
        for (dark in listOf(false, true)) {
            val display = DisplayHtml(HtmlSettings(useDarkMode = dark), classes, factories)
            val html = display.wrapPlainTextForReader("<pre class='generated-plain'>a  b</pre>")
            val doc = Jsoup.parse(html)
            val styles = doc.select("head > style")
            assertThat(styles).hasSize(1)
            val preRule = styles.single().data().substringAfter('}')
            assertThat(preRule.trim().lines().map { it.trim() }).isEqualTo(
                listOf(
                    "pre.generated-plain {", "white-space: pre-wrap;", "word-wrap: break-word;",
                    "font-family: sans-serif;", "margin-top: 0px;", "}",
                ),
            )
            assertThat(doc.select("body > pre.generated-plain").single().wholeText()).isEqualTo("a  b")
        }
    }

    @Test
    fun wrapMessageContent_putsMessageContentInBody() {
        val content = "Some text"

        val html = displayHtml.wrapMessageContent(content)

        assertThat(html).bodyText().isEqualTo(content)
    }

    @Test
    fun preservesPreformattedPipesAndLineEndings() {
        val fragment = "<pre>table\r\n  | left | right |\n| row | value |</pre>"

        val html = displayHtml.wrapPlainTextForReader(fragment)

        assertThat(html.substringAfter("<pre>").substringBefore("</pre>"))
            .isEqualTo(fragment.removeSurrounding("<pre>", "</pre>"))
    }

    @Test
    fun statusIsLiteralText() {
        val status = "Empty & <img src='example'>"
        assertThat(displayHtml.wrapStatusMessage(status)).bodyText().isEqualTo(status)
    }

    private fun Assert<String>.containsHtmlElement(cssQuery: String) = given { actual ->
        assertThat(actual).htmlElements(cssQuery).hasSize(1)
    }

    private fun Assert<String>.htmlElements(cssQuery: String) = transform { html ->
        Jsoup.parse(html).select(cssQuery)
    }

    private fun Assert<String>.bodyText() = transform { html ->
        Jsoup.parse(html).body().text()
    }

    private class FakeCssClassNameProvider(
        override val defaultNamespaceClassName: String = "mock defaultNamespaceClassName",
        override val rootClassName: String = "mock rootClassName",
        override val mainContentClassName: String = "mock mainContentClassName",
        override val plainTextMessagePreClassName: String = "mock plainTextMessagePreClassName",
        override val signatureClassName: String = "mock signatureClassName",
    ) : CssClassNameProvider
}
