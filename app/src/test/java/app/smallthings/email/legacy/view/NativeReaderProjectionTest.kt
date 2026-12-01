package app.smallthings.email.legacy.view

import android.app.Activity
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import assertk.assertThat
import assertk.assertions.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

class NativeReaderProjectionTest : RobolectricTest() {
    // Look at the actual worker input even on the preceding build, where it was the raw request field.
    private fun workerSource(body: NativeMessageBodyView): String {
        val request = ReflectionHelpers.getField<Any>(body, "message")
        val worker = request.javaClass.declaredMethods.singleOrNull { it.name == "layoutSource" }
        if (worker == null) return ReflectionHelpers.getField(request, "html")
        worker.isAccessible = true
        return worker.invoke(request) as String
    }

    @Test fun authoritativeAndPassiveRequestsResolveOneExactGeneratedPaletteWithBothGutters() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val source = "<html><head>${MessageHtmlThemeSlot.HEAD_PREFIX_HTML}</head><body><pre>one\n\ntwo</pre></body></html>"
            val view = NativeMessageBodyView(activity.get())
            view.configure(WebViewConfig(true, true, 125))
            view.displayPreview(source) {}
            val dark = workerSource(view)
            assertThat(dark).contains("padding-inline: 16px;")
            assertThat(dark).contains("color-scheme: dark;")
            assertThat(dark).contains("<pre>one\n\ntwo</pre>")
            assertThat(workerSource(view) === dark).isTrue()

            // Normal presentation handoff clears callbacks/leases but may retain exactly this source recipe.
            val enter = view.javaClass.methods.singleOrNull { it.name.startsWith("retireForSelected") }
            if (enter == null) view.retire() else enter.invoke(view)
            view.display(source, null, { null }, false) {}
            assertThat(workerSource(view) === dark).isTrue()

            view.configure(WebViewConfig(false, true, 100))
            view.display(source, null, { null }, false) {}
            val light = workerSource(view)
            assertThat(light).contains("color-scheme: light;")
            assertThat(light).doesNotContain("color-scheme: dark;")
            assertThat(light === dark).isFalse()
            view.retire()
        }
    }

    @Test fun authoredPanelRulesSurviveProjectionAndEditorKeepsItsOwnFormatting() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val panel = "<td bgcolor='#193955' style='padding:24px;color:white'>Gate 7</td>"
            val source = "<html><head><style>.stamp{color:navy}</style></head><body><table><tr>$panel</tr></table></body></html>"
            val view = NativeMessageBodyView(activity.get())
            view.configure(WebViewConfig(true, true, 100))
            view.display(source, null, { null }, false) {}
            val styled = workerSource(view)
            assertThat(styled).contains("<html data-email-reader>")
            assertThat(styled).contains(panel)
            assertThat(styled).contains(".stamp{color:navy}")
            // The 16px rule is scoped to explicit prose markers. This authored table has none.
            val document = org.jsoup.Jsoup.parse(styled)
            assertThat(document.select("[data-email-reader-prose]")).isEmpty()
            assertThat(document.selectFirst("td")!!.attr("style")).isEqualTo("padding:24px;color:white")
            assertThat(styled).doesNotContain("font-family: sans-serif;")
            view.displayQuote(source, null)
            assertThat(workerSource(view)).isEqualTo(source)
            view.retire()
        }
    }

    @Test fun sixtyFourCssSheetsAreAcceptedAndOnlyActiveSheetsCountTowardTheNativeLimit() {
        val parse = Class.forName("org.smallthingz.blitz.MailDom").getDeclaredMethod("parse", String::class.java)
        parse.isAccessible = true
        fun parseSheets(css: Int): Throwable? {
            val html = "<html><head>" + "<style type='TEXT/CSS'>p{color:navy}</style>".repeat(css) +
                "<style type='example/unused'>unused</style></head><body>End marker</body></html>"
            return try { parse.invoke(null, html); null }
            catch (error: java.lang.reflect.InvocationTargetException) { error.targetException }
        }
        assertThat(parseSheets(64)).isNull()
        assertThat(parseSheets(65)?.javaClass?.simpleName).isEqualTo("UnsupportedDocumentException")
    }
}
