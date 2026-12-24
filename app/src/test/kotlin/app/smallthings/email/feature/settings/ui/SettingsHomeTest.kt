package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.settings.SettingsHome.Action.*
import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHomeTest {
    private val first = AccountId(Uuid.fromLongs(0L, 0L))
    private val collision = AccountId(Uuid.fromLongs(1L, 1L shl 23))

    @Test
    fun debugVisibilityAndEmptyPanelEdges() {
        val home = SettingsHome(false, emptyList())
        assertEquals(Search, home.toolbarAction)
        assertEquals(
            listOf(Theme, MessageList, Interactions, Storage, ConnectedApps, Accounts, AddAccount, Backup, Export, Import),
            (0 until home.size).map { home.row(it).action },
        )
        assertTrue(home.row(1).first)
        assertTrue(home.row(4).last)
        assertTrue(home.row(6).first && home.row(6).last)
        assertEquals(Debug, SettingsHome(true, emptyList()).row(4).action)
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateAccountsAreRejected() {
        SettingsHome(false, listOf(first, first))
    }

    @Test
    fun collidingKeysSurviveInsertionAndRejectOldRows() {
        val old = SettingsHome(false, listOf(collision))
        val home = SettingsHome(false, listOf(first, collision), old)
        assertNotEquals(home.row(6).id, home.row(7).id)
        assertEquals(old.row(6).id, home.row(7).id)
        assertFalse(home.current(old.row(6), 7))
        assertFalse(home.move(old.row(6), 7, 6))
        assertEquals(-1, home.destination(old.row(6), 7, -1))
        val reversed = SettingsHome(false, listOf(collision, first), home)
        assertEquals(home.row(7).id, reversed.row(6).id)
        assertEquals(home.row(6).id, reversed.row(7).id)
    }

    @Test
    fun dragMovesOnlyAccountsAndRefreshesAccessibilityDirections() {
        val home = SettingsHome(false, listOf(first, collision))
        val dragged = home.row(6)
        assertTrue(dragged.first && dragged.down && !dragged.up)
        assertFalse(home.move(dragged, 6, 8))
        assertTrue(home.move(dragged, 6, 7))
        assertTrue(home.current(dragged, 7))
        assertFalse(home.current(dragged, 6))
        assertTrue(dragged.up && !dragged.down && !dragged.first)
        assertTrue(home.row(6).first && home.row(6).down)
        assertEquals(1, home.destination(dragged, 7, 0))
        assertEquals(0, home.destination(dragged, 7, -1))
        assertEquals(-1, home.destination(dragged, 7, 1))
    }
}
