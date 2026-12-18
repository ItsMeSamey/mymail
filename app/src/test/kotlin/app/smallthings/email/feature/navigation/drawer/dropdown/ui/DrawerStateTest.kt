package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import org.junit.Test

internal class DrawerStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                accounts = persistentListOf(),
                selectedAccountId = null,
                folders = persistentListOf(),
                selectedFolderId = null,
            ),
        )
    }
}
