package app.smallthings.email.feature.mail.message.reader.ui

import app.smallthings.email.backend.MailNativeLibrary

@JvmInline
internal value class ReaderRefileActions(private val mask: Int) {
    val canMove get() = mask and 1 != 0
    val canArchive get() = mask and 2 != 0
    val canSpam get() = mask and 4 != 0
    val canCopy get() = mask and 8 != 0
}

internal object NativeMessageCapability {
    // A reader can prepare its menu before its account and message reference are available.
    inline fun forReader(
        loaded: Boolean,
        outbox: Boolean,
        supportsMove: () -> Boolean,
        supportsCopy: () -> Boolean,
        archiveFolder: () -> Long?,
        spamFolder: () -> Long?,
        currentFolder: () -> Long,
    ): ReaderRefileActions {
        if (!loaded || outbox) return ReaderRefileActions(0)
        val move = supportsMove()
        val archive = if (move) archiveFolder() else null
        val spam = if (move) spamFolder() else null
        val current = if (archive != null || spam != null) currentFolder() else 0L
        MailNativeLibrary.load()
        return ReaderRefileActions(refile(move, supportsCopy(), current, archive ?: current, spam ?: current))
    }

    private external fun refile(move: Boolean, copy: Boolean, current: Long, archive: Long, spam: Long): Int
}
