package app.smallthings.email.legacy.mail.store.imap

internal object UidCopyResponse {
    fun parse(
        imapResponses: List<ImapResponse>,
        allowUntaggedResponse: Boolean = false,
        expectedSourceUids: Set<String>? = null,
    ): ImapMoveReceipt? {
        val mapping = linkedMapOf<String, String>()
        val destinations = mutableMapOf<Long, String>()
        var generation: Long? = null
        fun unusable() = if (expectedSourceUids == null) null else ImapMoveReceipt.unusable
        for (response in imapResponses) {
            if ((!allowUntaggedResponse && !response.isTagged) || response.size < 2 ||
                !ImapResponseParser.equalsIgnoreCase(response[0], Responses.OK) || !response.isList(1)
            ) continue
            val code = response.getList(1)
            if (code.isEmpty() || !ImapResponseParser.equalsIgnoreCase(code[0], Responses.COPYUID)) continue
            if (code.size != 4 || !code.isString(1) || !code.isString(2) || !code.isString(3)) return unusable()

            val current = uid(code.getString(1)) ?: return unusable()
            if (generation != null && current != generation) return unusable()
            generation = current
            val source = code.getString(2)
            val destination = code.getString(3)
            val limit = expectedSourceUids?.size ?: Int.MAX_VALUE
            val count = sequenceSize(source, limit) ?: return unusable()
            if (sequenceSize(destination, count) != count) return unusable()
            val consistent = CopyUidPairs.visit(source, destination) { from, to ->
                val previous = mapping.put(from, to)
                val previousSource = destinations.put(to.toLong(), from)
                (expectedSourceUids == null || from in expectedSourceUids) &&
                    (previous == null || previous == to) && (previousSource == null || previousSource == from)
            }
            if (!consistent) return unusable()
        }
        if (generation == null) return null
        if (expectedSourceUids != null &&
            expectedSourceUids.mapNotNull(::uid).toSet().size != expectedSourceUids.size
        ) return unusable()
        return ImapMoveReceipt(generation, mapping)
    }

    private fun uid(text: String) = text.toLongOrNull()?.takeIf { it in 1..0xFFFF_FFFFL }

    // A reply can cover only the submitted messages. Check every token and the total before expansion.
    private fun sequenceSize(atom: String, limit: Int): Int? {
        var size = 0L
        for (token in atom.splitToSequence(',')) {
            val colon = token.indexOf(':')
            val count = if (colon == -1) {
                uid(token) ?: return null
                1L
            } else {
                val first = uid(token.substring(0, colon)) ?: return null
                val last = uid(token.substring(colon + 1)) ?: return null
                kotlin.math.abs(last - first) + 1
            }
            size += count
            if (size > limit) return null
        }
        return size.toInt()
    }
}
