package app.smallthings.email.backend

internal object ThreadHeaderBackend {
    fun messageIds(references: String?, inReplyTo: String?): List<String> {
        if (references.isNullOrEmpty() && inReplyTo.isNullOrEmpty()) return emptyList()
        MailNativeLibrary.load()
        val ranges = spans(references, inReplyTo)
        return List(ranges.size / 2) { index ->
            val start = ranges[index * 2]
            val end = ranges[index * 2 + 1]
            if (start < 0) inReplyTo!!.substring(start.inv(), end) else references!!.substring(start, end)
        }
    }

    private external fun spans(references: String?, inReplyTo: String?): IntArray
}
