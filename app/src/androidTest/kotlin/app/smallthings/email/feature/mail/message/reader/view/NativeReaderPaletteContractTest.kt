package app.smallthings.email.legacy.view

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.legacy.message.html.DisplayHtml
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.jsoup.Jsoup
import org.smallthingz.ui.NativeReaderPalette
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeReaderPaletteContractTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val display = DisplayHtml(HtmlSettings(useDarkMode = false), object : CssClassNameProvider {
        override val defaultNamespaceClassName = "mail"
        override val rootClassName = "mail-root"
        override val mainContentClassName = "mail-main"
        override val plainTextMessagePreClassName = "mail-plain"
        override val signatureClassName = "mail-signature"
    }, emptyList())
    private val cleaner = HtmlProcessor(setOf("mail"), display)

    @Test fun darkRecognizedPaperChangesAndAuthoredPanelKeepsItsPaintAndInsets() {
        val html = cleaner.processForDisplay(
            """
            <html><head><meta name="color-scheme" content="light dark"></head><body>
            <table width="100%" bgcolor="#fafafa" cellpadding="0" cellspacing="0">
            <tr><td id="paper" style="background-color:rgb(255, 255, 255); padding:16px 20px; color:#222">
            <p id="ink" style="color:#333;line-height:1.5">Order confirmation</p></td></tr>
            <tr><td id="brand" style="background:#183657;color:#fff;padding:4px 24px">Brand footer</td></tr>
            </table></body></html>
            """.trimIndent(),
        )
        val clean = Jsoup.parse(html)
        assertThat(clean.getElementById("paper")!!.attr("data-email-reader-neutral")).isEqualTo("paper")
        assertThat(clean.getElementById("ink")!!.attr("data-email-reader-neutral")).isEqualTo("ink")
        assertThat(!clean.getElementById("brand")!!.hasAttr("data-email-reader-neutral")).isTrue()
        val projected = project(html, dark = true)
        val styles = projected.select("style").joinToString { it.data() }
        assertThat(styles.contains("[data-email-reader-neutral=\"paper\"]")).isTrue()
        val brand = projected.getElementById("brand")!!
        assertThat(brand.attr("style").contains("#183657")).isTrue()
        assertThat(brand.attr("style").contains("padding:4px 24px")).isTrue()
    }

    private fun project(source: String, dark: Boolean, original: Boolean = false): org.jsoup.nodes.Document {
        val palette = NativeReaderPalette.resolve(instrumentation.targetContext, dark)
        val html = NativeReaderProjection(source, palette, dark, "--quote", original).layoutSource()
        return Jsoup.parse(ExtendedMessageDocument.prepare(html).html)
    }

    @Test fun generatedAndCleanedProseHaveSixteenPixelCssGuttersOnBothSides() {
        val authored = cleaner.processForDisplay("<p>Visible prose</p>")
        val generated = display.wrapPlainTextForReader("<pre>Visible prose</pre>")
        for (dark in listOf(false, true)) {
            for (source in listOf(authored, generated)) {
                val document = project(source, dark)
                assertThat(document.body().text()).isEqualTo("Visible prose")
                assertThat(document.select("style").any { it.data().contains("padding-inline: 16px") }).isTrue()
                if (source == authored) assertThat(document.select("[data-email-reader-prose]").isNotEmpty()).isTrue()
            }
        }
    }

    @Test fun originalColorsKeepReaderGutterForInlineZeroPadding() {
        val source = cleaner.processForDisplay("<body style='margin:0;padding:0'>Gutter witness</body>")
        val doc = project(source, dark = true, original = true)
        assertThat(doc.body().text()).isEqualTo("Gutter witness")
        assertThat(doc.select("style").any { it.data().contains("padding-inline: 16px") }).isTrue()
    }

    @Test fun emptyEditorSpanKeepsBidirectionalCellOrderAndAuthoredInsets() {
        for (dir in listOf("ltr", "rtl")) for (original in listOf(false, true)) {
            val first = if (dir == "rtl") "מערב" else "West"
            val last = if (dir == "rtl") "מזרח" else "East"
            for (span in listOf("", "<span></span>")) {
                val source = cleaner.processForDisplay("""<table dir="$dir" width="100%">
                    <tr><td>$first$span</td><td>$last</td></tr>
                    <tr><td style="padding:0 24px">Inset$span</td><td>Tail</td></tr></table>""")
                val table = project(source, dark = true, original = original).select("table").single()
                assertThat(table.attr("dir")).isEqualTo(dir)
                assertThat(table.select("td").eachText()).isEqualTo(listOf(first, last, "Inset", "Tail"))
                assertThat(table.select("td")[2].attr("style").contains("padding:0 24px")).isTrue()
            }
        }
    }
}
