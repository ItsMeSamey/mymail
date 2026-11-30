package app.smallthings.email.compat.html.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBackgroundImageReplayTest {
    private val table = "https://example.test/table.png?x=1&y=2"
    private val head = "https://example.test/header.png"
    private val cell = "https://example.test/cell.png?x=1&y=2"
    private val aliases = mapOf(table to "cid:reader-table", head to "cid:reader-head", cell to "cid:reader-cell")

    private fun sanitize(source: String): String {
        val display = object : HtmlHeadPrefixProvider {
            override val headHtml = ""
            override val headPrefixHtml = "<!--generated-->"
        }
        return HtmlProcessor(emptySet(), display).processForDisplay(source)
    }

    private fun notice(): String = sanitize("""
        <head><style>.mast{background-image: url("$head"); color:#123; padding:12px 20px}</style></head>
        <body><table width='100%' background='$table'><tr><td class='mast'
        style='color:#345; background-image:url("$cell"); padding:10px 24px'>
        <a href='$cell'>Original link</a> and text</td></tr></table></body>
    """.trimIndent())

    @Test
    fun freshApprovalSeesAllThreeOriginalUrlsAndUsesOriginalBytes() {
        val source = notice()
        val admitted = mutableSetOf<String>()
        val fresh = ReaderImageSources.project(source) { admitted += it; null }
        assertEquals(aliases.keys, admitted)
        assertSame(source, fresh.html)
        assertFalse(fresh.allExternalImagesCached)
    }

    @Test
    fun cachedReopenChangesOnlyUrlBytesInAllThreeLocations() {
        val source = notice()
        val expected = source.replace("background=\"${table.replace("&", "&amp;")}\"", "background=\"cid:reader-table\"")
            .replace("url(\"$head\")", "url(\"cid:reader-head\")")
            .replace("url(&quot;${cell.replace("&", "&amp;")}&quot;)", "url(&quot;cid:reader-cell&quot;)")
        val cached = ReaderImageSources.project(source, aliases::get)
        assertEquals(expected, cached.html)
        assertTrue(cached.allExternalImagesCached)
        assertTrue(cached.html.contains("href=\"${cell.replace("&", "&amp;")}\""))
        assertEquals(3, Regex("cid:reader-").findAll(cached.html).count())
    }

    @Test
    fun aMissingEntryKeepsItsSourceAndConsent() {
        val source = notice()
        val partial = ReaderImageSources.project(source, (aliases - cell)::get)
        assertFalse(partial.allExternalImagesCached)
        assertTrue(partial.html.contains("cid:reader-table"))
        assertTrue(partial.html.contains("cid:reader-head"))
        assertTrue(partial.html.contains("url(&quot;${cell.replace("&", "&amp;")}&quot;)"))
    }

    @Test
    fun unprovedInlineEncodingAndNonBackgroundCssStayWithSender() {
        val image = "<img src='https://example.test/header.png'>"
        val css = "<p style='background-image:url(&#34;$cell&#34;); color:red'>Notice</p>"
        val other = "<style>.x{list-style-image:url($head)}</style>"
        val observed = mutableListOf<String>()
        val result = ReaderImageSources.project(image + css + other) { observed += it; aliases[it] }
        assertEquals(listOf(head), observed)
        assertEquals("<img src='cid:reader-head'>" + css + other, result.html)
        assertFalse(result.allExternalImagesCached)
    }
    @Test
    fun unquotedSingleQuotedAndWhitespacePaddedAttributeKeepTheirDelimiters() {
        val source = sanitize("""<style>.one{background:url($head) center}.two{background-image:url('$cell')}</style>
            <table background="  $table  "><tr><td>End</td></tr></table>""")
        val result = ReaderImageSources.project(source, aliases::get)
        val expected = source.replace("url($head)", "url(cid:reader-head)")
            .replace("url('$cell')", "url('cid:reader-cell')")
            .replace("background=\"  ${table.replace("&", "&amp;")}  \"", "background=\"  cid:reader-table  \"")
        assertTrue(result.allExternalImagesCached)
        assertEquals(expected, result.html)
        assertEquals(3, Regex("cid:reader-").findAll(result.html).count())
    }

}
