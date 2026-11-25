package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException

internal object ImapCommandSplitter {
    fun splitCommand(prefix: String, suffix: String, groupedIds: GroupedIds, lengthLimit: Int): List<String> {
        val commands = mutableListOf<String>()
        val ending = if (suffix.isEmpty()) "" else " $suffix"
        val fixedBytes = prefix.toByteArray().size + 1L + ending.toByteArray().size
        val tokens = groupedIds.ids.sorted().asSequence().map { it.toString() } +
            groupedIds.idGroups.asSequence().map { it.toString() }
        val ids = StringBuilder()
        for (token in tokens) {
            if (fixedBytes + token.length > lengthLimit) {
                throw MessagingException("IMAP command exceeds the maximum length for a single UID or range")
            }
            if (ids.isNotEmpty() && fixedBytes + ids.length + 1 + token.length > lengthLimit) {
                commands.add("$prefix $ids$ending")
                ids.setLength(0)
            }
            if (ids.isNotEmpty()) ids.append(',')
            ids.append(token)
        }
        if (ids.isNotEmpty()) commands.add("$prefix $ids$ending")
        return commands
    }
}
