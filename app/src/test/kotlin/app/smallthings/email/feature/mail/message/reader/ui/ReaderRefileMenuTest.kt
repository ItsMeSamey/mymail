package app.smallthings.email.feature.mail.message.reader.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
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

        // Reuse the inflated menu while changing folder/account capabilities.
        for (mask in 0..15) {
            val move = mask and 1 != 0
            val available = listOf(move, move && mask and 2 != 0, move && mask and 4 != 0, mask and 8 != 0)
            NativeMessageCapability.forReader(
                loaded = true, outbox = false, supportsMove = { move }, supportsCopy = { mask and 8 != 0 },
                archiveFolder = { if (mask and 2 != 0) 2L else 1L },
                spamFolder = { if (mask and 4 != 0) 3L else null }, currentFolder = { 1L },
            ).bindTo(menu)
            assertThat(refile.isVisible).isEqualTo(available.any { it })
            assertThat(menu.findItem(R.id.delete).isVisible).isEqualTo(true)
            actions.forEachIndexed { index, (direct, nested) ->
                assertThat(menu.findItem(direct) == null).isEqualTo(true)
                assertThat(fallback.findItem(nested).isVisible).isEqualTo(available[index])
            }
        }
    }
}
