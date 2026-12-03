package app.smallthings.email.feature.mail.message.reader.ui

import android.view.Menu
import app.smallthings.email.android.R

internal fun Menu.prepareRefileActions(
    canMove: Boolean,
    canArchive: Boolean,
    canSpam: Boolean,
    canCopy: Boolean,
) {
    val refile = findItem(R.id.refile)
    val submenu = checkNotNull(refile.subMenu)
    submenu.findItem(R.id.refile_move).isVisible = canMove
    submenu.findItem(R.id.refile_archive).isVisible = canArchive
    submenu.findItem(R.id.refile_spam).isVisible = canSpam
    submenu.findItem(R.id.refile_copy).isVisible = canCopy
    refile.isVisible = submenu.hasVisibleItems()
}
