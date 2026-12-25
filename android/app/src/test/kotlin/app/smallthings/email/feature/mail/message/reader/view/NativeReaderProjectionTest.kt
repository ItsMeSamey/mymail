package app.smallthings.email.legacy.view

import android.app.Activity
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import assertk.assertThat
import assertk.assertions.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

// Exercise the actual Rust projection, not a replacement Android renderer.
class NativeReaderProjectionTest : RobolectricTest() {
    private fun workerSource(body: NativeMessageBodyView): String =
        ReflectionHelpers.getField<NativeReaderProjection>(body, "readerProjection").layoutSource()

    private fun shorthandDocument(
        paint: String, dark: Boolean, original: Boolean = false, sheet: String = "", parentStyle: String = "",
    ): org.jsoup.nodes.Document {
        val message = """<html><head><style>$sheet</style></head><body><table width="240" style="$parentStyle">
            <tr><td id="card" rowspan="2" dir="rtl" style="$paint">Card</td><td id="paper">One</td></tr>
            <tr><td>Two</td></tr></table></body></html>"""
        val source = app.smallthings.email.compat.html.cleaner.HtmlSanitizer.display(
            message, false, app.smallthings.email.compat.html.cleaner.HtmlDisplayPolicy("", null, emptyList()),
        )
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val colors = org.smallthingz.ui.NativeReaderPalette.resolve(activity.get(), dark)
            val projection = NativeReaderProjection(source, colors, dark, "--quote", original)
            return org.jsoup.Jsoup.parse(ExtendedMessageDocument.prepare(projection.layoutSource()).html)
        }
    }

    private fun lastLiteral(style: String, property: String): Int? {
        val value = style.split(';').lastOrNull { it.substringBefore(':').trim() == property }
            ?.substringAfter(':')?.substringBefore('!')?.trim() ?: return null
        if (value.startsWith('#') && value.length == 9) return Integer.rotateRight(value.drop(1).toLong(16).toInt(), 8)
        return when (value.lowercase()) {
            "#fff", "white" -> android.graphics.Color.WHITE
            "#000", "black" -> android.graphics.Color.BLACK
            else -> if (value.matches(Regex("#[a-fA-F0-9]{6}"))) android.graphics.Color.parseColor(value) else null
        }
    }

    private fun checkMatchedShorthand(dark: Boolean) {
        val white = android.graphics.Color.WHITE
        val black = android.graphics.Color.BLACK
        val sourceFill = if (dark) white else black
        val nominal = if (dark) black else android.graphics.Color.rgb(246, 246, 246)
        val shorthand = if (dark) "#fff no-repeat" else "no-repeat #000"
        val ink = if (dark) "#000" else "#fff"
        val style = "padding:20px;border:1px solid #345678;background:$shorthand !important;color:$ink"
        val matched = shorthandDocument(style, dark).getElementById("card")!!
        val final = matched.attr("style")
        // The original shorthand still resets its other longhands. The selected color override has its priority.
        assertThat(final).contains("background:$shorthand !important")
        assertThat(final).contains("padding:20px")
        assertThat(final).contains("border:1px solid #345678")
        assertThat(matched.attr("dir")).isEqualTo("rtl")
        assertThat(matched.attr("rowspan")).isEqualTo("2")
        assertThat(matched.childrenSize()).isEqualTo(0)
        val actualFill = lastLiteral(final, "background-color") ?: sourceFill
        val actualInk = checkNotNull(lastLiteral(final, "color"))
        val contrast = androidx.core.graphics.ColorUtils.calculateContrast(actualInk, actualFill)
        assertThat(actualFill, "Extended fill; ink=$actualInk, contrast=$contrast").isEqualTo(nominal)
        assertThat(contrast >= 4.5).isTrue()
        assertThat(shorthandDocument(style, dark, original = true).getElementById("card")!!.attr("style")).isEqualTo(style)
    }

    @Test fun darkReaderAdaptsAWhiteNoRepeatCard() = checkMatchedShorthand(true)
    @Test fun lightReaderAdaptsABlackNoRepeatCard() = checkMatchedShorthand(false)

    @Test fun shorthandResetsAndPrioritiesKeepTheWinningSolidFillAndSenderGeometry() {
        val blue = android.graphics.Color.rgb(40, 78, 130)
        val ink = "color:white"
        for (dark in listOf(false, true)) {
            val opposite = if (dark) "#fff" else "#000"
            val override = "background:$opposite no-repeat;background-color:#284e82 !important;$ink"
            val card = shorthandDocument(override, dark).getElementById("card")!!
            assertThat(lastLiteral(card.attr("style"), "background-color")).isEqualTo(blue)
            assertThat(card.childrenSize()).isEqualTo(0)
            for (plain in listOf("background:#284e82 no-repeat;$ink", "background:no-repeat transparent;$ink",
                    "background:rgba(40,78,130,.5) no-repeat;$ink")) {
                val actual = shorthandDocument(plain, dark).getElementById("card")!!
                assertThat(actual.attr("style")).contains(plain.substringBefore(';'))
                assertThat(actual.childrenSize()).isEqualTo(0)
            }
            // Important stylesheet shorthand wins over the normal inline fill, preserving ancillary declarations.
            val sheet = "#card{background:$opposite no-repeat !important}"
            val styled = shorthandDocument("background-color:#284e82;padding:17px;color:$opposite", dark, sheet = sheet)
            val label = styled.getElementById("card")!!
            assertThat(label.attr("style")).contains("padding:17px")
            assertThat(styled.select("style").any { it.data().contains("background:$opposite no-repeat !important") }).isTrue()
            assertThat(lastLiteral(label.attr("style"), "background-color"))
                .isEqualTo(if (dark) android.graphics.Color.BLACK else android.graphics.Color.rgb(246, 246, 246))
        }
    }

    @Test fun unprovenShorthandsKeepTheirFullDeclarationAndGetAnIndependentReadableTextBacking() {
        val unknown = listOf(
            "#fff no-repeat center", "#fff no-repeat no-repeat", "var(--missing, #fff) no-repeat",
            "#fff no-repeat url(cid:brand)", "linear-gradient(white,black),linear-gradient(black,white)",
            "#fff" + " ".repeat(140) + "no-repeat",
        )
        for (value in unknown) {
            val source = "background:$value;color:black"
            val card = shorthandDocument(source, true).getElementById("card")!!
            assertThat(card.attr("style")).contains("background:$value")
            val span = card.children().single()
            assertThat(span.text()).isEqualTo("Card")
            assertThat(androidx.core.graphics.ColorUtils.calculateContrast(
                checkNotNull(lastLiteral(span.attr("style"), "color")),
                checkNotNull(lastLiteral(span.attr("style"), "background-color")),
            ) >= 4.5).isTrue()
            val original = shorthandDocument(source, true, original = true).getElementById("card")!!
            assertThat(original.attr("style")).isEqualTo(source)
            assertThat(original.childrenSize()).isEqualTo(0)
        }
        val complete = shorthandDocument("--paper:#fff no-repeat;background:var(--paper);color:black", true)
        assertThat(lastLiteral(complete.getElementById("card")!!.attr("style"), "background-color")).isEqualTo(android.graphics.Color.BLACK)
        val unresolved = "background:#fff no-repeat center;background-image:none;color:white"
        assertThat(shorthandDocument(unresolved, true).getElementById("card")!!.childrenSize()).isEqualTo(1)
        val reset = "background:#fff no-repeat center;background-image:none;background-color:#284e82;color:white"
        assertThat(shorthandDocument(reset, true).getElementById("card")!!.childrenSize()).isEqualTo(0)
    }

    @Test fun extendedSingleImageKeepsItsGradientOrBlockedImageTreatmentAndMixedShorthandStaysUncertain() {
        // The separate white row enables the authored dark paper projection and its blocked-image CSS.
        val sheet = "#paper{background-color:white}"
        val gradient = "background:linear-gradient(#111,#222);color:white"
        val division = "background:linear-gradient(calc(90deg / 2),#111,#222);color:white"
        val url = "background:url(cid:brand);color:white"
        val mixed = "background:linear-gradient(#111,#222),linear-gradient(#111,#222);color:white"
        for (dark in listOf(false, true)) {
            for (source in listOf(gradient, division)) {
                val safe = shorthandDocument(source, dark, sheet = sheet).getElementById("card")!!
                assertThat(safe.attr("style")).contains(source.substringBefore(';'))
                assertThat(safe.childrenSize()).isEqualTo(0)
            }
            val image = shorthandDocument(url, dark, sheet = sheet).getElementById("card")!!
            assertThat(image.attr("style")).contains("background:url(cid:brand)")
            if (dark) assertThat(image.attr("style")).contains("background-color:var(--mail-ink-backing,")
            val backed = image.children().single()
            assertThat(backed.attr("style")).contains("color:inherit")
            assertThat(lastLiteral(backed.attr("style"), "background-color")).isNotNull()
            val layers = shorthandDocument(mixed, dark, sheet = sheet).getElementById("card")!!
            assertThat(layers.attr("style")).contains(mixed.substringBefore(';'))
            val local = layers.children().single()
            assertThat(lastLiteral(local.attr("style"), "color")).isNotNull()
            assertThat(lastLiteral(local.attr("style"), "background-color")).isNotNull()
            for (source in listOf(gradient, division, url, mixed)) {
                val original = shorthandDocument(source, dark, original = true, sheet = sheet).getElementById("card")!!
                assertThat(original.attr("style")).isEqualTo(source)
                assertThat(original.childrenSize()).isEqualTo(0)
            }
        }
    }

    @Test fun plainSpaceRgbKeepsItsExistingForcedLightAndOriginalSemantics() {
        val source = "background:rgb(0 0 0);color:white"
        val cell = shorthandDocument(source, dark = false).getElementById("card")!!
        assertThat(lastLiteral(cell.attr("style"), "background-color")).isEqualTo(android.graphics.Color.rgb(246, 246, 246))
        assertThat(cell.childrenSize()).isEqualTo(0)
        val original = shorthandDocument(source, dark = false, original = true).getElementById("card")!!
        assertThat(original.attr("style")).isEqualTo(source)
        assertThat(original.childrenSize()).isEqualTo(0)
    }

    @Test fun transparentImageResetLeavesWhiteInkOnTheOpaqueNavyParent() {
        val parent = "background-color:#000080"
        val navy = android.graphics.Color.rgb(0, 0, 128)
        for (dark in listOf(false, true)) {
            for (reset in listOf("none", "initial", "unset", "no-repeat")) {
                val source = "background:$reset;color:white"
                val card = shorthandDocument(source, dark, parentStyle = parent).getElementById("card")!!
                assertThat(card.attr("style")).contains("background:$reset")
                assertThat(card.childrenSize()).isEqualTo(0)
                assertThat(card.closest("table")!!.attr("style")).contains(parent)
                val ink = checkNotNull(lastLiteral(card.attr("style"), "color"))
                assertThat(androidx.core.graphics.ColorUtils.calculateContrast(ink, navy) >= 4.5).isTrue()
                val original = shorthandDocument(source, dark, original = true, parentStyle = parent).getElementById("card")!!
                assertThat(original.attr("style")).isEqualTo(source)
                assertThat(original.childrenSize()).isEqualTo(0)
            }
        }
    }

    @Test fun unsetOnTheCustomPropertyCannotCertifyATransparentCell() {
        val parent = "background-color:#000080;--paint:#fff no-repeat"
        val source = "--paint:unset;background:var(--paint);color:white"
        for (dark in listOf(false, true)) {
            val card = shorthandDocument(source, dark, parentStyle = parent).getElementById("card")!!
            val span = card.children().single()
            assertThat(span.text()).isEqualTo("Card")
            val ink = checkNotNull(lastLiteral(span.attr("style"), "color"))
            val backing = checkNotNull(lastLiteral(span.attr("style"), "background-color"))
            assertThat(androidx.core.graphics.ColorUtils.calculateContrast(ink, backing) >= 4.5).isTrue()
            val original = shorthandDocument(source, dark, original = true, parentStyle = parent).getElementById("card")!!
            assertThat(original.attr("style")).isEqualTo(source)
            assertThat(original.closest("table")!!.attr("style")).isEqualTo(parent)
            assertThat(original.childrenSize()).isEqualTo(0)
        }
    }

    @Test fun inheritedAliasKeepsItsDefiningScopeAndCssWideAllResetsBothPaintChannels() {
        val parent = "--tone:#fff no-repeat;--paint:var(--tone)"
        val child = "--tone:#284e82 no-repeat;background:var(--paint);color:white"
        val broadReset = "background:#284e82 no-repeat;all:initial;display:table-cell;color:white"
        for ((style, root) in listOf(child to parent, broadReset to "")) {
            val card = shorthandDocument(style, dark = false, parentStyle = root).getElementById("card")!!
            val span = card.children().single()
            assertThat(span.text()).isEqualTo("Card")
            assertThat(androidx.core.graphics.ColorUtils.calculateContrast(
                checkNotNull(lastLiteral(span.attr("style"), "color")),
                checkNotNull(lastLiteral(span.attr("style"), "background-color")),
            ) >= 4.5).isTrue()
            val original = shorthandDocument(style, dark = false, original = true, parentStyle = root).getElementById("card")!!
            assertThat(original.attr("style")).isEqualTo(style)
            assertThat(original.childrenSize()).isEqualTo(0)
        }
        val restored = "all:initial;display:table-cell;background-color:#284e82;background-image:none;color:white"
        assertThat(shorthandDocument(restored, false).getElementById("card")!!.childrenSize()).isEqualTo(0)
        val earlierImportant = "background:#284e82 no-repeat !important;all:initial;display:table-cell;color:white"
        assertThat(shorthandDocument(earlierImportant, false).getElementById("card")!!.childrenSize()).isEqualTo(0)
    }

    @Test fun normalNoRepeatCannotOutrankConditionalAuthorImportantPaint() {
        val style = "background:#000 no-repeat;color:#fff"
        val sheet = "@media (min-width:0px){#card{background-color:#284e82 !important}}"
        val matched = shorthandDocument(style, dark = false, sheet = sheet)
        val card = matched.getElementById("card")!!
        assertThat(card.attr("style")).isEqualTo(style)
        assertThat(matched.select("style").any { "#284e82 !important" in it.data() }).isTrue()
        val span = card.children().single()
        assertThat(lastLiteral(span.attr("style"), "color")).isEqualTo(android.graphics.Color.WHITE)
        assertThat(lastLiteral(span.attr("style"), "background-color")).isEqualTo(android.graphics.Color.BLACK)
    }

    @Test fun generatedProjectionReusesOnePaletteAndPreservesBothGutters() {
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

            view.retireForSelected()
            assertThat(workerSource(view)).isSameInstanceAs(dark)

            view.configure(WebViewConfig(false, true, 100))
            view.displayPreview(source) {}
            val light = workerSource(view)
            assertThat(light).contains("color-scheme: light;")
            assertThat(light).doesNotContain("color-scheme: dark;")
            assertThat(light === dark).isFalse()
            view.retire()
        }
    }

    @Test fun bothAdjacentSourcesReuseTheirPreparedProjectionOnlyForTheSamePaletteAndSource() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val context = activity.get()
            val colors = context.nativeReaderPalette()
            val renderer = NativeMessageBodyView(context)
            renderer.configure(WebViewConfig(false, true, 100))
            val neighbors = listOf("previous", "next").map { name ->
                val source = "<html><head></head><body>$name</body></html>"
                NativeReaderProjection.capture(context, source, colors, false, false)
            }
            for (neighbor in neighbors.reversed()) {
                val ready = neighbor.layoutSource()
                renderer.displayPreparedPreview(neighbor.source, neighbor) {}
                assertThat(workerSource(renderer)).isSameInstanceAs(ready)
            }
            renderer.displayPreparedPreview(neighbors.first().source, neighbors.last()) {}
            assertThat(workerSource(renderer)).contains("previous")
            renderer.configure(WebViewConfig(true, true, 100))
            renderer.displayPreparedPreview(neighbors.first().source, neighbors.first()) {}
            assertThat(workerSource(renderer) === neighbors.first().layoutSource()).isFalse()
            renderer.retire()
        }
    }

    @Test fun authoredPanelRulesSurviveProjectionAndEditorKeepsItsOwnFormatting() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val panel = "<td bgcolor='#193955' style='padding:24px;color:white'>Gate 7</td>"
            val source = "<html><head><style>.stamp{color:navy}</style></head><body><table><tr>$panel</tr></table></body></html>"
            val view = NativeMessageBodyView(activity.get())
            view.configure(WebViewConfig(true, true, 100))
            view.displayPreview(source) {}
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
            assertThat(ReflectionHelpers.getField<NativeReaderProjection>(view, "readerProjection")).isNull()
            view.retire()
        }
    }

    @Test fun multirowTablesRetainContentAndReuseThemedHtml() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val colors = activity.get().nativeReaderPalette()
            fun body(content: String) = "<html><head></head><body bgcolor='#ffffff'>$content</body></html>"
            fun row(value: Int) = "<table><tr><td rowspan='$value'>Route details</td></tr></table>"
            fun projection(source: String, original: Boolean = false, dark: Boolean = true) =
                NativeReaderProjection(source, colors, dark, "quote-border", original)

            for (dark in listOf(false, true)) {
                for (span in listOf(0, 2)) {
                    val extended = projection(body(row(span)), dark = dark)
                    assertThat(extended.layoutSource()).contains("Route details")
                    assertThat(extended.layoutSource()).isSameInstanceAs(extended.layoutSource())
                }
            }
            for (supported in listOf("", row(1), "<template>${row(2)}</template>")) {
                val ordinary = projection(body(supported))
                assertThat(ordinary.layoutSource()).isSameInstanceAs(ordinary.layoutSource())
            }
            val original = projection(body(row(2)), original = true)
            assertThat(original.layoutSource()).isSameInstanceAs(original.layoutSource())
        }
    }
}
