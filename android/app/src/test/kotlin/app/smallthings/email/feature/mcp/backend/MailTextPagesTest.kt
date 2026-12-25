package app.smallthings.email.feature.mcp.backend

import org.junit.Assert.*
import org.junit.Test

class MailTextPagesTest {
    @Test
    fun oneCodePointPagesRoundTripSupplementaryCharacters() {
        val text = "A😀𐐷e\u0301🚀Z"
        var offset = 0
        val pieces = mutableListOf<String>()
        do {
            val page = MailTextPages.page(text, offset, 1)
            pieces += page.text
            assertEquals(1, page.text.codePointCount(0, page.text.length))
            page.nextOffset?.let { assertTrue(it > offset) }
            offset = page.nextOffset ?: break
        } while (true)
        assertEquals(text, pieces.joinToString(""))
        assertEquals(listOf("A", "😀", "𐐷", "e", "\u0301", "🚀", "Z"), pieces)
    }

    @Test
    fun offsetIsInCodePointsAndEndPageIsEmpty() {
        assertEquals(MailTextPages.Page("B", null), MailTextPages.page("😀B", 1, 1))
        assertEquals(MailTextPages.Page("", null), MailTextPages.page("😀B", 2, 1))
        assertEquals(MailTextPages.Page("", null), MailTextPages.page("", 0, 1))
        assertEquals(MailTextPages.Page("😀B", null), MailTextPages.page("😀B", 0, 8192))
    }

    @Test
    fun invalidOffsetsAndLimitsFailExplicitly() {
        failure("invalid_page") { MailTextPages.page("text", -1, 1) }
        failure("invalid_page") { MailTextPages.page("text", 0, 0) }
        failure("invalid_page") { MailTextPages.page("text", 0, 8193) }
        failure("invalid_offset") { MailTextPages.page("😀", 2, 1) }
        failure("invalid_offset") { MailTextPages.page("text", Int.MAX_VALUE, 1) }
    }

    @Test
    fun unpairedSurrogatesAreNeverReturnedOrReplacedSilently() {
        for (text in listOf("\uD83D", "\uDE00", "x\uD83Dy", "\uDE00\uD83D")) {
            failure("invalid_unicode") { MailTextPages.page(text, 0, 1) }
            failure("invalid_unicode") { MailTextPages.requireUnicode(text) }
        }
    }

    @Test
    fun pageUsesOriginalUtf16AcrossInspectionWindows() {
        val prefix = "x".repeat(4095)
        val text = prefix + "😀Z"
        assertEquals(MailTextPages.Page("😀", 4096), MailTextPages.page(text, 4095, 1))
        assertEquals(MailTextPages.Page("Z", null), MailTextPages.page(text, 4096, 1))
        assertEquals(MailTextPages.Page("", null), MailTextPages.page(text, 4097, 1))
        failure("invalid_unicode") { MailTextPages.page(prefix + "\uD800" + "x", -1, 0) }
        failure("invalid_unicode") { MailTextPages.page(prefix + "\uD800", 0, 1) }
    }

    @Test
    fun mimeBudgetMatchesPlatformByteSizeWithoutUsingTheStrictPageError() {
        for (text in listOf("", "A\u0000¢€😀", "x".repeat(4095) + "𐐷é", "\uD800x\uDC00")) {
            assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), MailTextPages.utf8Size(text))
        }
        failure("invalid_unicode") { MailTextPages.requireUnicode("\uD800x\uDC00") }
    }

    private fun failure(code: String, action: () -> Unit) {
        try {
            action()
            fail("Expected $code")
        } catch (exception: MailBackendException) {
            assertEquals(code, exception.code)
        }
    }
}
