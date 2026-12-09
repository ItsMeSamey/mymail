package app.smallthings.email.feature.mail.message.reader.ui

import android.view.Menu
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary

@JvmInline
internal value class ReaderRefileActions(private val mask: Int) {
    val canMove get() = mask and 1 != 0
    val canArchive get() = mask and 2 != 0
    val canSpam get() = mask and 4 != 0
    val canCopy get() = mask and 8 != 0

    fun bindTo(menu: Menu) {
        val refile = menu.findItem(R.id.refile)
        val submenu = checkNotNull(refile.subMenu)
        submenu.findItem(R.id.refile_move).isVisible = canMove
        submenu.findItem(R.id.refile_archive).isVisible = canArchive
        submenu.findItem(R.id.refile_spam).isVisible = canSpam
        submenu.findItem(R.id.refile_copy).isVisible = canCopy
        refile.isVisible = submenu.hasVisibleItems()
    }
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

    // The dialog owns the confirmed destination, not the account's current spam folder.
    inline fun canConfirmSpam(
        destination: Long,
        currentFolder: Long,
        outbox: Boolean,
        configuredSpam: () -> Long?,
        supportsMove: () -> Boolean,
    ): Boolean {
        if (destination <= 0 || outbox || configuredSpam() != destination) return false
        return forReader(
            loaded = true, outbox = false, supportsMove = supportsMove, supportsCopy = { false },
            archiveFolder = { null }, spamFolder = { destination }, currentFolder = { currentFolder },
        ).canSpam
    }

    private external fun refile(move: Boolean, copy: Boolean, current: Long, archive: Long, spam: Long): Int
}
