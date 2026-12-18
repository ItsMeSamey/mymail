package app.smallthings.email.legacy.ui.managefolders

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderListRowsTest {
    private val inbox = FolderListItem(3L, 0, "Inbox")
    private val receipts = FolderListItem(4L, 0, "Receipts")
    private val archive = FolderListItem(5L, 0, "Archive")

    @Test
    fun filterKeepsFolderOrderAndUsesCaseInsensitiveAlternativeTerms() {
        val rows = filterFolderRows(listOf(inbox, receipts, archive), "ARK  ARCH INB", Locale.ROOT)

        assertEquals(listOf(inbox.copy(first = true), archive.copy(last = true)), rows)
    }

    @Test
    fun roleLabelsAreSearchableEvenWhenOneDuplicatesThePhysicalName() {
        val alias = FolderListItem(9L, 0, "Deleted Items", roles = listOf("Archive", "Trash"))
        val sameName = FolderListItem(10L, 0, "Sent", roles = listOf("Sent"))
        assertEquals(null, sameName.roleDetail(Locale.ROOT))
        val results = filterFolderRows(listOf(alias, sameName), "trash", Locale.ROOT)
        assertEquals(listOf(9L), results.map { it.folderId })
        assertEquals("Deleted Items", results.single().displayName)
    }

    @Test
    fun visibleRowsGetNewPanelEdgesAfterFilterAndFolderRefresh() {
        val folders = listOf(inbox, receipts, archive)
        assertEquals(
            listOf(inbox.copy(first = true), receipts, archive.copy(last = true)),
            filterFolderRows(folders, "", Locale.ROOT),
        )
        assertEquals(
            listOf(receipts.copy(first = true, last = true)),
            filterFolderRows(folders, "receipts", Locale.ROOT),
        )
        assertTrue(filterFolderRows(listOf(inbox, archive), "receipts", Locale.ROOT).isEmpty())
    }
}
