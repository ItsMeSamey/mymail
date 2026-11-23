package app.smallthings.email.feature.mcp.ui

import java.util.UUID

/**
 * A single immutable plaintext body. Cursors disclose no offsets, account IDs or credentials.
 * The owning controller checks authority, generation and TTL before exposing any page.
 */
internal class McpBodyPreview(
    val id: String,
    val revision: Long,
    val fingerprint: String,
    val generation: Long,
    val createdElapsed: Long,
    val review: McpUiOperationReview,
    private val text: String?,
) {
    private val starts = ArrayList<Int>()
    private val tokens = HashMap<Int, String>()
    private val indices = HashMap<String, Int>()

    init {
        starts.add(0)
        if (text != null) {
            var offset = 0
            var pageBytes = 0
            var totalBytes = 0L
            while (offset < text.length) {
                val char = text[offset]
                val width = if (char.isHighSurrogate()) {
                    require(offset + 1 < text.length && text[offset + 1].isLowSurrogate())
                    2
                } else {
                    require(!char.isLowSurrogate())
                    1
                }
                val bytes = when {
                    width == 2 -> 4
                    char.code < 0x80 -> 1
                    char.code < 0x800 -> 2
                    else -> 3
                }
                if (pageBytes + bytes > PAGE_BYTES) {
                    starts.add(offset)
                    pageBytes = 0
                }
                pageBytes += bytes
                totalBytes += bytes
                require(totalBytes <= MAX_BODY_BYTES)
                offset += width
            }
        }
    }

    fun firstPage(): McpUiBodyPage? = if (text == null) null else page(0)

    fun page(cursor: String): McpUiBodyPage? = indices[cursor]?.let(::page)

    private fun page(index: Int): McpUiBodyPage {
        val body = checkNotNull(text)
        val end = starts.getOrNull(index + 1) ?: body.length
        return McpUiBodyPage(
            text = body.substring(starts[index], end),
            previousCursor = if (index > 0) token(index - 1) else null,
            nextCursor = if (index + 1 < starts.size) token(index + 1) else null,
        )
    }

    private fun token(index: Int): String = tokens.getOrPut(index) {
        UUID.randomUUID().toString().also { indices[it] = index }
    }

    override fun toString(): String = "McpBodyPreview(<private approval content>)"

    companion object {
        const val PAGE_BYTES = 8 * 1024
        const val MAX_BODY_BYTES = 32L * 1024 * 1024
        const val TTL_MILLIS = 2 * 60_000L
    }
}
