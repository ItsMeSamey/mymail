package app.smallthings.email.compat.feature.account.setup.navigation

import app.smallthings.email.compat.feature.account.setup.domain.SetupEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupNavigatorTest {
    // NativeNavigationHost owns entries and saved state in production. This fixture
    // records only its push / retain-through-anchor / pop contract.
    private class Stack(val entries: MutableList<String> = mutableListOf()) {
        var exits = 0
        var finished: AccountSetupRoute? = null

        fun navigator(automatic: Boolean, specialFolders: Boolean) = SetupNavigator(
            automatic, specialFolders,
            navigate = { route, anchor ->
                val index = entries.indexOfLast { it == anchor }
                if (index >= 0) entries.subList(index + 1, entries.size).clear()
                entries.add(route)
            },
            pop = {
                if (entries.size > 1) {
                    entries.removeAt(entries.lastIndex)
                    true
                } else {
                    false
                }
            },
            onBack = { exits++ }, onFinish = { finished = it },
        )
    }

    @Test
    fun manualFlowKeepsTheRightEditorAcrossValidationFolderSelectionAndRestore() {
        val initial = Stack()
        val first = initial.navigator(automatic = false, specialFolders = true)
        initial.entries.add(first.startRoute(false))
        first.dispatch(SetupEvent.DiscoveryResult)
        assertEquals("incoming-server/config", initial.entries.last())
        first.dispatch(SetupEvent.IncomingEdited)
        assertEquals("incoming-server/validation", initial.entries.last())
        first.dispatch(SetupEvent.ScreenBack)
        assertEquals("incoming-server/config", initial.entries.last())
        first.dispatch(SetupEvent.IncomingEdited)
        first.dispatch(SetupEvent.IncomingValidated)
        assertEquals(listOf("autoconfig", "incoming-server/config", "outgoing-server/config"), initial.entries)
        first.dispatch(SetupEvent.OutgoingEdited)
        assertEquals("outgoing-server/validation", initial.entries.last())
        first.dispatch(SetupEvent.OutgoingValidated)
        assertEquals("special-folders", initial.entries.last())

        val restored = Stack(initial.entries.toMutableList())
        val next = restored.navigator(first.automatic, first.specialFolders)
        next.dispatch(SetupEvent.FoldersEdited)
        next.dispatch(SetupEvent.ScreenBack)
        assertEquals("special-folders", restored.entries.last())
        next.dispatch(SetupEvent.FoldersDetected)
        next.dispatch(SetupEvent.ScreenBack)
        assertEquals("outgoing-server/config", restored.entries.last())

        next.specialFolders = false
        next.dispatch(SetupEvent.OutgoingEdited)
        next.dispatch(SetupEvent.OutgoingValidated)
        assertEquals("display-options", restored.entries.last())
        next.dispatch(SetupEvent.DisplayAccepted)
        assertEquals("sync-options", restored.entries.last())
        next.dispatch(SetupEvent.SyncAccepted)
        assertEquals("create-account", restored.entries.last())
        next.dispatch(SetupEvent.AccountCreated, "synthetic-id")
        assertEquals(AccountSetupRoute.AccountSetup("synthetic-id"), restored.finished)
        assertEquals(0, restored.exits)
    }

    @Test
    fun automaticSetupPrunesValidatorsAndBackExitsBothStartRoutes() {
        val stack = Stack()
        val setup = stack.navigator(automatic = true, specialFolders = true)
        stack.entries.add(setup.startRoute(false))
        setup.dispatch(SetupEvent.DiscoveryResult)
        assertEquals("incoming-server/validation", stack.entries.last())
        setup.dispatch(SetupEvent.IncomingValidated)
        assertEquals(listOf("autoconfig", "outgoing-server/validation"), stack.entries)
        setup.dispatch(SetupEvent.OutgoingValidated)
        assertEquals(listOf("autoconfig", "special-folders"), stack.entries)
        setup.dispatch(SetupEvent.FoldersDetected)
        assertEquals(listOf("autoconfig", "display-options"), stack.entries)
        setup.dispatch(SetupEvent.ScreenBack)
        assertEquals(listOf("autoconfig"), stack.entries)
        setup.dispatch(SetupEvent.DiscoveryBack)
        assertEquals(1, stack.exits)

        val shortcut = Stack()
        val start = shortcut.navigator(automatic = true, specialFolders = false)
        shortcut.entries.add(start.startRoute(true))
        assertEquals(listOf("incoming-server/validation"), shortcut.entries)
        start.dispatch(SetupEvent.ScreenBack)
        assertEquals(1, shortcut.exits)
    }
}
