package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.compat.backend.testing.InMemoryBackendFolder
import app.smallthings.email.compat.backend.testing.InMemoryBackendStorage
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.store.imap.FolderListItem
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderRefreshDiagnosticsTest {
    private val prefix = "旅行&/"
    private val archive = prefix + "Archive"
    private val storage = InMemoryBackendStorage()
    private val logger = TestLogger()

    @Test
    fun refreshLogsCountsWithoutFolderIdentifiersOrDisplayNames() {
        val privateMarker = "folder-owner@example.invalid"
        val added = "add-$privateMarker"
        val displayName = "display-$privateMarker"
        stored("remove-$privateMarker")

        refresh(prefix + added) { displayName }

        assertEquals(setOf(added), storage.folders.keys)
        assertEquals(displayName, storage.getFolder(added).name)
        val diagnostics = logger.events.map { it.message }
        assertTrue(diagnostics.any { "creating 1 folders" in it })
        assertTrue(diagnostics.any { "removing 1 folders" in it })
        assertFalse(diagnostics.any { privateMarker in it })
    }

    @Test
    fun missingSnapshotDoesNotRemoveOfflineFolders() {
        val retained = stored(archive)
        refresh()
        assertSame(retained, storage.getFolder(archive))
        assertEquals("offline:$archive", retained.name)
    }

    @Test
    fun decodedNamespaceKeepsExistingFullIdAndItsOfflineState() {
        val retained = stored(archive)
        stored("Gone")

        repeat(2) { refresh(archive, prefix + "New") }

        assertEquals(setOf(archive, "New"), storage.folders.keys)
        assertSame(retained, storage.getFolder(archive))
        assertEquals("Archive", retained.name)
        assertEquals(42L, retained.extraNumbers["uidValidity"])
    }

    @Test
    fun bothStoredSpellingsArePreservedWithoutMergingOrReclassifying() {
        val full = stored(archive)
        val relative = stored("Archive")

        refresh(archive)

        assertEquals(setOf(archive, "Archive"), storage.folders.keys)
        assertSame(full, storage.getFolder(archive))
        assertSame(relative, storage.getFolder("Archive"))
        assertEquals("offline:$archive", full.name)
        assertEquals("offline:Archive", relative.name)
    }

    @Test
    fun overlappingServerNamesLeaveAmbiguousOfflineRowAloneAndReconcileUnrelatedRows() {
        val retained = stored(archive)
        stored("Gone")

        refresh(archive, prefix + archive, prefix + "New")

        assertSame(retained, storage.getFolder(archive))
        assertEquals("offline:$archive", retained.name)
        assertEquals(setOf(archive, prefix + archive, "New"), storage.folders.keys)
    }

    @Test
    fun freshNestedAndInboxNamesGetDistinctAddressableIdsAndSurviveRefresh() {
        val names = arrayOf("INBOX", archive, prefix + archive, prefix + "INBOX")

        refresh(*names)
        val first = storage.folders.toMap()
        refresh(*names.reversedArray())

        assertEquals(setOf("INBOX", "Archive", prefix + archive, prefix + "INBOX"), storage.folders.keys)
        for ((id, folder) in first) assertSame(folder, storage.getFolder(id))
    }

    @Test
    fun newlyListedNestedNamesDoNotStealOrGetHiddenByExistingIds() {
        val oldFull = stored(archive)
        refresh("INBOX", archive)
        val inbox = storage.getFolder("INBOX")
        oldFull.name = "retained archive"
        inbox.name = "retained inbox"

        val names = arrayOf("INBOX", archive, prefix + "INBOX", prefix + archive)
        refresh(*names.reversedArray())
        val expanded = storage.folders.toMap()
        refresh(*names)

        assertEquals(setOf("INBOX", archive, prefix + "INBOX", prefix + archive), expanded.keys)
        assertEquals(expanded.keys, storage.folders.keys)
        for ((id, folder) in expanded) assertSame(folder, storage.getFolder(id))
        assertSame(inbox, storage.getFolder("INBOX"))
        assertSame(oldFull, storage.getFolder(archive))
        assertEquals("retained inbox", inbox.name)
        assertEquals("retained archive", oldFull.name)
        assertEquals("INBOX", storage.getFolder(prefix + "INBOX").name)
        assertEquals(archive, storage.getFolder(prefix + archive).name)
    }

    private fun stored(id: String) = InMemoryBackendFolder("offline:$id", FolderType.REGULAR).also {
        it.extraNumbers["uidValidity"] = 42L
        storage.folders[id] = it
    }

    private fun refresh(vararg names: String, displayName: (String) -> String = { it.removePrefix(prefix) }) {
        val store = object : ImapStore by TestImapStore() {
            override val combinedPrefix = prefix
            override fun getFolders() = names.map { FolderListItem(it, displayName(it), FolderType.REGULAR) }
        }
        CommandRefreshFolderList(storage, store, logger).refreshFolderList()
    }
}
