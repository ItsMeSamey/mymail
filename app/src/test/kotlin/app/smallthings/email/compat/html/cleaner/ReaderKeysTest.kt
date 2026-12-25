package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import org.jsoup.Jsoup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Independent JDK framing oracle. No stored messages, network, disk or real accounts. */
class ReaderKeysTest {
    private fun sha(write: DataOutputStream.() -> Unit): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val discard = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) {}
        }
        DataOutputStream(DigestOutputStream(discard, digest)).use(write)
        return digest.digest()
    }

    private fun DataOutputStream.field(s: String) { writeLong(s.length.toLong()); writeChars(s) }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private val owner = ReaderHtmlCache.ProjectionOwner(7, "a\u0000\uD800", -3L, Long.MIN_VALUE,
        "u\uDC00", 13, -200, true)
    private val account = sha { field(owner.account) }.hex() + "-"
    private val folder = account + sha { writeLong(owner.folder) }.hex() + "-"
    private val name = folder + sha { writeLong(owner.id); field(owner.uid) }.hex()

    @Test fun pathsAndRawBodies() {
        assertEquals(account, ProjectionRecord.accountPrefix(owner.account))
        assertEquals(folder, ProjectionRecord.folderPrefix(owner.account, owner.folder))
        assertEquals(name, ProjectionRecord.fileName(owner.account, owner.folder, owner.id, owner.uid))
        for (n in listOf(0, 1, 4095, 4096, 4097, 8193, 262144)) {
            val body = "x".repeat(n) + if (n == 0) "" else "🌊\uD800\u0000"
            assertEquals(sha { writeChars(body) }.hex(), ReaderHtmlCache.shared.contentDigest(body))
        }
    }

    @Test fun projectedAndCanonicalAreDifferentDomains() {
        val style = ReaderHtmlCache.ProjectionStyle(false, true, Int.MIN_VALUE, -1, 3, 4, "quote", "canvas")
        val source = "a".repeat(8191) + "🌊\uD800"
        val projected = ProjectionRecord.address(owner, style, source, 5)
        assertEquals(name, projected.fileName)
        assertArrayEquals(sha {
            field("reader-projection-rust-v1"); writeLong(1); writeLong(5); field(name)
            listOf(13L, -200L, 1L, 0L, 1L, Int.MIN_VALUE.toLong(), -1L, 3L, 4L).forEach { writeLong(it) }
            field("quote"); field("canvas"); field(source)
        }, projected.signature)

        val selected = ReaderHtmlCache.Message(ReaderHtmlCache.shared, 7, owner.account, owner.folder, owner.id, owner.uid)
        val digest = sha { writeChars(source) }.hex()
        for (prefix in listOf(null, "", "p\u0000")) {
            val classes = List(96) { "c" + (it % 5) }
            val policy = HtmlDisplayPolicy("head", prefix, classes)
            val canonical = ProjectionRecord.canonicalAddress(selected, 13, policy, digest, 5)
            assertEquals(name, canonical.fileName)
            assertArrayEquals(sha {
                field("sanitized-reader-sha256-v3"); writeLong(5); field(name); writeLong(13); field("head")
                writeLong(if (prefix == null) 0 else 1)
                if (prefix != null) field(prefix)
                writeLong(classes.size.toLong())
                classes.forEach { field(it) }
                field(digest)
            }, canonical.signature)
        }
    }
}

class ReaderTextEdgesTest {
    private val marker = "data-email-reader-text-edge"
    private val processor = HtmlProcessor(setOf("mail"), object : HtmlHeadPrefixProvider {
        override val headHtml = ""
        override val headPrefixHtml = "<!--reader-->"
    })

    private fun edges(body: String, css: String = "") = Jsoup.parse(processor.processForDisplay(
        "<html><head><style>$css</style></head><body>$body</body></html>",
    )).select("[$marker]").associate { it.id() to it.attr(marker) }

    @Test fun nestedTextSharesOnlyFlushSidesAndPreservesEdgeArtwork() {
        val table = """<table width="100%" cellspacing="0" cellpadding="0"><tr><td>
            <table class="edition" cellspacing="0" cellpadding="0">
            <tr><td><img width="100%" src="cid:hero"></td></tr>
            <tr><td><p id="lead">Your <b>report</b></p></td></tr>
            <tr><td class="spaced"><p id="next">More</p></td></tr>
            </table></td></tr></table>"""
        val css = ".edition{width:100%}.spaced{padding-left:24px}"
        assertThat(edges(table, css)).isEqualTo(mapOf("lead" to "both", "next" to "right"))
        assertThat(edges(table, "$css body.mail{padding:0 20px}")).isEqualTo(emptyMap())
        assertThat(edges(table, "$css @media(max-width:480px){.spaced{padding:20px}}")).isEqualTo(mapOf("lead" to "both"))
    }

    @Test fun onlyExteriorColumnSidesGetInsetsInTheRowDirection() {
        for ((direction, expected) in listOf(
            "ltr" to mapOf("first" to "left", "last" to "right"),
            "rtl" to mapOf("first" to "right", "last" to "left"),
        )) {
            val row = """<table dir="$direction" width="100%" cellspacing="0" cellpadding="0"><tr>
                <td id="first">First</td><td>Middle</td><td id="last">Last</td></tr></table>"""
            assertThat(edges(row)).isEqualTo(expected)
        }
    }

    @Test fun mixedCaseDirectionOverridesItsParentForExteriorCellPadding() {
        for ((direction, firstSide, lastSide) in listOf(
            Triple("RtL", "right", "left"),
            Triple("LtR", "left", "right"),
        )) {
            val parent = if (firstSide == "right") "ltr" else "rtl"
            val reset = "padding:0!important"
            val html = """<body dir="$parent"><table dir="$direction" width="100%" cellspacing="0" cellpadding="0"><tr>
                <td style="$reset" align="$firstSide">First</td><td>Middle</td><td style="$reset" align="$lastSide">Last</td>
                </tr></table></body>"""
            val cells = Jsoup.parse(processor.processForDisplay(html)).select("td")
            val gutter = "var(--smallthings-email-text-edge-gutter, 0px)"
            assertThat(cells.map { it.attr(marker) }).isEqualTo(listOf(firstSide, "", lastSide))
            assertThat(cells.map { it.attr("style") }).isEqualTo(listOf(
                "$reset;padding-$firstSide:$gutter!important", "", "$reset;padding-$lastSide:$gutter!important",
            ))
        }
    }

    @Test fun anUnstyledChildlessSpanContributesNoInkToAnExteriorTextCell() {
        fun table(first: String, tag: String = "td") =
            "<table width='100%' cellspacing='0' cellpadding='0'><tr><$tag id='first'>$first</$tag>" +
                "<td id='last'>East</td></tr></table>"
        for (tag in listOf("td", "th")) {
            val control = edges(table("West", tag))
            assertThat(control).isEqualTo(mapOf("first" to "left", "last" to "right"))
            assertThat(edges(table("West<span></span>", tag))).isEqualTo(control)
        }
        for (content in listOf("<span></span>", "West<span class='icon'></span>",
                "West<span style='border-left:1px solid'></span>", "West<b><span></span></b>")) {
            assertThat(edges(table(content))["first"]).isEqualTo(null)
        }
        for (css in listOf("span:empty::after{content:'x'}", "span{width:12px;border-left:1px solid}",
                "@media(max-width:500px){span{display:inline-block}}")) {
            assertThat(edges(table("West<span></span>"), css)["first"]).isEqualTo(null)
        }
        val narrow = table("West<span></span>").replace("100%", "80%")
        assertThat(edges(narrow)["first"]).isEqualTo(null)
        val deep = "<div>".repeat(20) + table("West<span></span>") + "</div>".repeat(20)
        assertThat(edges(deep)["first"]).isEqualTo(null)
        assertThat(edges(table("West" + "<span></span>".repeat(200)))).isEqualTo(emptyMap())
        val preserved = Jsoup.parse(processor.processForDisplay(table("West<span></span>")))
        assertThat(preserved.select("#first > span:empty").size).isEqualTo(1)
    }

    @Test fun rowSpansAndShortRowsDoNotExposeInteriorCellEdges() {
        val html = """<table width="100%" cellspacing="0" cellpadding="0"><tr><td rowspan="2" id="a">A</td>
            <td colspan="2" id="b">B</td></tr><tr><td id="middle">C</td><td id="d">D</td></tr>
            <tr><td id="short">E</td></tr></table>"""
        assertThat(edges(html)).isEqualTo(mapOf("a" to "left", "b" to "right", "d" to "right", "short" to "left"))
    }

    @Test fun aNestedRtlTableCanExposeOnlyTheSideItsOuterCellTouches() {
        val html = """<table width="100%"><tr><td><table dir="rtl" width="100%"><tr>
            <th id="inner-right">Right</th><th id="inner-left" style="padding-inline-start:12px">Left</th>
            </tr></table></td><td id="middle" dir="rtl">Middle</td><td id="end">End</td></tr></table>"""
        assertThat(edges(html)).isEqualTo(mapOf("inner-left" to "left", "end" to "right"))
    }

    @Test fun directBodyTextKeepsTheAuthoredSideOfAnImportantReset() {
        val source = """<html><head></head><body style="padding:0 24px 0 0!important">Hello <b>reader</b></body></html>"""
        val body = Jsoup.parse(processor.processForDisplay(source)).body()
        assertThat(body.attr(marker)).isEqualTo("left")
        assertThat(body.attr("style").substringBefore(";padding-left:")).isEqualTo("padding:0 24px 0 0!important")
    }

    @Test fun authoredQuoteAndNarrowCardsKeepTheirOwnInsets() {
        val html = """<p id="start">Intro</p><blockquote style="margin:0 24px">Reply</blockquote>
            <table width="280"><tr><td>Card</td></tr></table><p id="end">End</p>"""
        assertThat(edges(html)).isEqualTo(mapOf("start" to "both", "end" to "both"))
    }
}
