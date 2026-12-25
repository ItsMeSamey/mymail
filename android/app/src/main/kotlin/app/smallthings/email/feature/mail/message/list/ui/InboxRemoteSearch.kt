package app.smallthings.email.legacy.ui.messagelist

/** Main-thread adapter for one Rust projection word. No URI, mailbox or UID crosses JNI. */
internal class InboxRemoteSearch {
    private var word = 0L
    val performed get() = word != 0L
    val pending get() = word > 0L
    val sending get() = word == 2L
    val downloading get() = (word ushr 62) == 1L
    val total get() = ((word ushr 31) and Int.MAX_VALUE.toLong()).toInt()
    val position get() = unpackPosition(word)
    val hasMore get() = word < 0L && position < total

    fun begin() = step(1)
    fun started() = step(2)
    fun downloading(total: Int, limit: Int) = step(3, total, limit)
    fun finish(remainder: Int) = step(4, remainder)
    fun discard() = step(5)

    inner class Page internal constructor(internal val previous: Long, internal val next: Long) {
        internal val owner get() = this@InboxRemoteSearch
        val start get() = unpackPosition(previous)
        val end get() = unpackPosition(next)
    }

    fun previewPage(size: Int, limit: Int): Page? {
        val next = InboxLoading.remoteV1(word, 6, size, limit)
        return if (next == -1L) null else Page(word, next)
    }

    fun commitPage(page: Page): Boolean {
        if (page.owner !== this || page.previous != word) return false
        word = page.next
        return true
    }

    private fun step(event: Int, first: Int = 0, second: Int = 0): Boolean {
        val next = InboxLoading.remoteV1(word, event, first, second)
        if (next == -1L) return false
        word = next
        return true
    }
}

private fun unpackPosition(word: Long) = (word and Int.MAX_VALUE.toLong()).toInt()
