package app.smallthings.email.feature.mcp.backend

/** Fixed native SQL shape and positional binds; no caller value becomes SQL. */
internal object MailSearchPlan {
    private val plan = MailTextPages.searchPlan()
    private val minimum = plan[17].toInt()
    private val maximum = plan[18].toInt()
    private val queryBytes = plan[19].toLong()
    private val lookahead = plan[20].toInt()
    private val like = plan[21]

    fun admits(query: MailQuery, textBytes: Long): Boolean =
        query.limit in minimum..maximum && (query.beforeId == null || query.beforeId > 0) && textBytes <= queryBytes

    fun scope(query: MailQuery): Int =
        (if (query.folderId != null) 1 else 0) or (if (query.beforeId != null) 2 else 0) or
            (if (!query.text.isNullOrEmpty()) 4 else 0)

    fun condition(scope: Int): String = plan[scope]

    fun order(limit: Int): String = plan[16] + (limit + lookahead)

    fun arguments(scope: Int, query: MailQuery): Array<String> {
        val slots = plan[8 + scope]
        var pattern: String? = null
        return Array(slots.length) { index ->
            when (slots[index]) {
                'F' -> checkNotNull(query.folderId).toString()
                'B' -> checkNotNull(query.beforeId).toString()
                'T' -> pattern ?: literal(checkNotNull(query.text)).also { pattern = it }
                else -> error("Unknown mail search bind")
            }
        }
    }

    private fun literal(text: String): String = buildString(text.length + 2) {
        val escape = like[0]
        val wildcard = like[1]
        append(wildcard)
        for (unit in text) {
            if (unit in like) append(escape)
            append(unit)
        }
        append(wildcard)
    }
}
