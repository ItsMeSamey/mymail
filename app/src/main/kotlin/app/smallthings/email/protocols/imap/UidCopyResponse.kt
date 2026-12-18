package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend

internal object UidCopyResponse {
    fun parse(
        imapResponses: List<ImapResponse>,
        allowUntaggedResponse: Boolean = false,
        expectedSourceUids: Set<String>? = null,
    ): ImapMoveReceipt? {
        fun unusable() = if (expectedSourceUids == null) null else ImapMoveReceipt.unusable
        val codes = imapResponses.mapNotNull { row ->
            if ((!allowUntaggedResponse && !row.isTagged) || row.replyView() and 0x4000 == 0) return@mapNotNull null
            val code = row.getList(1)
            if (code.size != 4 || !code.isString(1) || !code.isString(2) || !code.isString(3)) return unusable()
            code
        }
        if (codes.isEmpty()) return null
        if (codes.size > Int.MAX_VALUE / 2 || (expectedSourceUids?.size ?: 0) > Int.MAX_VALUE - codes.size) return unusable()

        // Pass references, not expanded ranges. Preserve platform decimal
        // parsing for generation and noncanonical submitted keys.
        val facts = LongArray(codes.size + (expectedSourceUids?.size ?: 0))
        codes.forEachIndexed { i, code -> facts[i] = code.getString(1).toLongOrNull() ?: 0L }
        expectedSourceUids?.forEachIndexed { i, text ->
            val uid = text.toLongOrNull()?.takeIf { it > 0 } ?: return unusable()
            facts[codes.size + i] = if (uid.toString() == text) uid else -uid
        }
        val atoms = Array(codes.size * 2) { i -> codes[i / 2].getString(2 + i % 2) }
        val words = MailBackend.copyReceipt(atoms, facts, expectedSourceUids != null) ?: return unusable()
        val mapping = linkedMapOf<String, String>()
        for (i in 1 until words.size) {
            mapping[(words[i] ushr 32).toString()] = (words[i] and 0xffff_ffffL).toString()
        }
        return ImapMoveReceipt(words[0], mapping)
    }
}
