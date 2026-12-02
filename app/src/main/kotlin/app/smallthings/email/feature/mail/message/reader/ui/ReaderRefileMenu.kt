package app.smallthings.email.feature.mail.message.reader.ui

import android.view.Menu
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings

internal fun Menu.prepareRefileActions(
    settings: DisplayVisualSettings,
    fullscreen: Boolean,
    canMove: Boolean,
    canArchive: Boolean,
    canSpam: Boolean,
    canCopy: Boolean,
) {
    val refile = findItem(R.id.refile)
    val submenu = checkNotNull(refile.subMenu)
    fun place(shortcutId: Int, fallbackId: Int, available: Boolean, shortcutEnabled: Boolean) {
        val direct = !fullscreen && shortcutEnabled
        findItem(shortcutId).isVisible = available && direct
        submenu.findItem(fallbackId).isVisible = available && !direct
    }

    place(R.id.move, R.id.refile_move, canMove, settings.isMessageViewMoveActionVisible)
    place(R.id.archive, R.id.refile_archive, canArchive, settings.isMessageViewArchiveActionVisible)
    place(R.id.spam, R.id.refile_spam, canSpam, settings.isMessageViewSpamActionVisible)
    place(R.id.copy, R.id.refile_copy, canCopy, settings.isMessageViewCopyActionVisible)
    refile.isVisible = submenu.hasVisibleItems()
}
