package app.smallthings.email.feature.mcp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpBodyPreviewTest {
    @Test
    fun `utf8 paging preserves astral text and never exceeds byte limit`() {
        val original = "a".repeat(8191) + "😀" + "é".repeat(5000) + "\nlast"
        val cache = cache(original)
        val first = requireNotNull(cache.firstPage())
        assertEquals(8191, first.text.toByteArray(Charsets.UTF_8).size)
        assertNull(first.previousCursor)
        val pages = mutableListOf(first)
        while (pages.last().nextCursor != null) {
            pages.add(requireNotNull(cache.page(requireNotNull(pages.last().nextCursor))))
        }
        assertEquals(original, pages.joinToString("") { it.text })
        pages.forEach {
            assertTrue(it.text.toByteArray(Charsets.UTF_8).size <= 8192)
            assertFalse(it.text.lastOrNull()?.isHighSurrogate() == true)
            assertFalse(it.text.firstOrNull()?.isLowSurrogate() == true)
        }
        val back = cache.page(requireNotNull(pages[1].previousCursor))
        assertEquals(first, back)
    }

    @Test
    fun `cursor from a different snapshot cannot select a body page`() {
        val first = cache("first".repeat(4000))
        val second = cache("second".repeat(4000))
        val firstCursor = requireNotNull(first.firstPage()?.nextCursor)
        val secondCursor = requireNotNull(second.firstPage()?.nextCursor)
        assertNotEquals(firstCursor, secondCursor)
        assertNull(second.page(firstCursor))
        assertNull(first.page("8192"))
        assertNull(first.page(""))
    }

    @Test
    fun `absent and empty plaintext retain distinct preview meanings`() {
        assertNull(cache(null).firstPage())
        assertEquals(McpUiBodyPage("", null, null), cache("").firstPage())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unpaired high surrogate is rejected instead of silently changing approved bytes`() {
        cache("\uD83D")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unpaired low surrogate is rejected instead of silently changing approved bytes`() {
        cache("\uDE00")
    }

    @Test
    fun `preview owns copies of lists supplied by the runtime`() {
        val from = mutableListOf("one@example.invalid")
        val attachments = mutableListOf(McpUiAttachment("one.txt", 3, "digest"))
        val preview = McpLocalPreview(
            "fingerprint", McpUiOperationKind.SEND, from = from, attachments = attachments,
        )
        from[0] = "changed@example.invalid"
        attachments.clear()
        assertEquals(listOf("one@example.invalid"), preview.from)
        assertEquals(1, preview.attachments.size)
    }

    private fun cache(body: String?): McpBodyPreview {
        val request = McpUiOperationRequest(
            "operation", 1, "Agent", "Account", McpUiOperationKind.SEND, "Subject", 1000,
        )
        return McpBodyPreview(
            request.id, request.revision, "fingerprint", 1, 10,
            McpUiOperationReview(request, "fingerprint"), body,
        )
    }
}
