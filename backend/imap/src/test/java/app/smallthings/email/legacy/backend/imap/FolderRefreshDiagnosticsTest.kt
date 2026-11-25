package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.store.imap.FolderListItem
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import net.thunderbird.components.core.logging.Logger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class FolderRefreshDiagnosticsTest {
    @Test
    fun refreshLogsCountsWithoutFolderIdentifiersOrDisplayNames() {
        val privateMarker = "folder-owner@example.invalid"
        val added = FolderListItem("add-$privateMarker", "display-$privateMarker", FolderType.REGULAR)
        val removed = "remove-$privateMarker"
        val store = mock<ImapStore> { on { getFolders() } doReturn listOf(added) }
        val updater = mock<BackendFolderUpdater>()
        val storage = mock<BackendStorage> {
            on { getFolderServerIds() } doReturn listOf(removed)
            on { createFolderUpdater() } doReturn updater
        }
        val logger = mock<Logger>()

        CommandRefreshFolderList(storage, store, logger).refreshFolderList()

        verify(updater).deleteFolders(listOf(removed))
        val diagnostics = mockingDetails(logger).invocations.flatMap { call ->
            call.arguments.filterIsInstance<Function0<*>>().map { it.invoke().toString() }
        }
        assertTrue(diagnostics.any { "creating 1 folders" in it })
        assertTrue(diagnostics.any { "removing 1 folders" in it })
        assertFalse(diagnostics.any { privateMarker in it })
    }
}
