package app.smallthings.email.feature.mail.message.reader.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class ReaderRefileMenuTest : RobolectricTest() {
    @Test
    fun rebindingTheReaderMenuPlacesEachAvailableActionExactlyOnce() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val context = ContextThemeWrapper(app, R.style.Theme2_Main_Light)
        val menu = PopupMenu(context, View(context)).apply { inflate(R.menu.message_view_option_menu) }.menu
        val refile = menu.findItem(R.id.refile)
        val fallback = checkNotNull(refile.subMenu)
        val actions = listOf(
            R.id.move to R.id.refile_move,
            R.id.archive to R.id.refile_archive,
            R.id.spam to R.id.refile_spam,
            R.id.copy to R.id.refile_copy,
        )

        // Reuse the same inflated menu, as the reader does after a pane or account change.
        for (fullscreen in listOf(false, true)) {
            for (availableMask in 0..15) {
                val move = availableMask and 1 != 0
                val available = listOf(
                    move,
                    move && (availableMask and 2 != 0),
                    move && (availableMask and 4 != 0),
                    availableMask and 8 != 0,
                )
                for (shortcutMask in 0..15) {
                    val shortcuts = actions.indices.map { shortcutMask and (1 shl it) != 0 }
                    val settings = DisplayVisualSettings(
                        isMessageViewMoveActionVisible = shortcuts[0],
                        isMessageViewArchiveActionVisible = shortcuts[1],
                        isMessageViewSpamActionVisible = shortcuts[2],
                        isMessageViewCopyActionVisible = shortcuts[3],
                    )
                    menu.prepareRefileActions(
                        settings, fullscreen, available[0], available[1], available[2], available[3],
                    )

                    val fallbackExpected = actions.indices.any { available[it] && (fullscreen || !shortcuts[it]) }
                    assertThat(refile.isVisible).isEqualTo(fallbackExpected)
                    for ((index, ids) in actions.withIndex()) {
                        val direct = menu.findItem(ids.first)
                        val nested = fallback.findItem(ids.second)
                        assertThat(direct.isVisible).isEqualTo(available[index] && !fullscreen && shortcuts[index])
                        assertThat(nested.isVisible).isEqualTo(available[index] && (fullscreen || !shortcuts[index]))
                    }
                }
            }
        }
    }
}
