package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.display.DisplayFolder
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.ui.folder.drawableResource
import app.smallthings.email.compat.legacy.ui.folder.folderDrawable
import org.smallthingz.ui.NativeAccountMenu
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeFolderIconTest {
    @Test
    fun accountAndUnifiedSpecialFoldersUseTheSameNativeIconCodes() {
        val regular = MailDisplayFolder(
            AccountIdFactory.of("00000000-0000-4000-8000-000000000001"),
            Folder(1, "Example", FolderType.REGULAR, false), 0, 0,
        )
        fun check(type: FolderType, role: FolderRole, code: Int, drawable: Int) {
            val physical = regular.copy(folder = regular.folder.copy(type = type))
            assertEquals(code, folderIconCode(physical))
            assertEquals(drawable, type.drawableResource())
            assertEquals(drawable, folderIcon(physical))
            assertEquals(drawable, folderIcon(UnifiedDisplayFolder(role, 0, 0)))
            assertEquals(code, folderIconCode(UnifiedDisplayFolder(role, 0, 0)))
        }
        check(FolderType.INBOX, FolderRole.INBOX, 1, R.drawable.ic_inbox)
        check(FolderType.OUTBOX, FolderRole.OUTBOX, 2, R.drawable.ic_outbox)
        check(FolderType.SENT, FolderRole.SENT, 3, R.drawable.ic_send)
        check(FolderType.TRASH, FolderRole.TRASH, 4, R.drawable.ic_delete)
        check(FolderType.DRAFTS, FolderRole.DRAFTS, 5, R.drawable.ic_draft)
        check(FolderType.ARCHIVE, FolderRole.ARCHIVE, 6, R.drawable.ic_archive)
        check(FolderType.SPAM, FolderRole.SPAM, 7, R.drawable.ic_report)
        assertEquals(R.drawable.ic_folder, FolderType.REGULAR.drawableResource())
        assertEquals(R.drawable.ic_folder, folderDrawable(-1))
        assertEquals(R.drawable.ic_folder, folderDrawable(8))
        assertEquals(0, folderIconCode(regular))
        assertEquals(0, folderIconCode(object : DisplayFolder by regular {}))
    }

    @Test
    fun portableOpeningReturnsTheSelectedPhysicalIdOrUnifiedRoleWithoutReencodingIt() {
        assumeTrue(System.getProperty("smallthingz.requireNativeMenu") == "true")
        val owner = AccountIdFactory.of("00000000-0000-4000-8000-000000000001")
        val physical = FolderType.entries.mapIndexed { index, type ->
            MailDisplayFolder(owner, Folder((1L shl 53) + index, type.name, type, false), 2, 1)
        }
        val unified = FolderRole.entries.map { UnifiedDisplayFolder(it, 2, 1) }
        for (rows in listOf(physical, unified)) {
            val choices = rows.associateBy { it.folderId }
            for (selected in rows) PortableFolderOpening().use { menu ->
                assertEquals(NativeAccountMenu.REFRESH,
                    menu.project(selected.accountId, selected.folderId, choices, false) { it.folderId })
                assertEquals(choices.keys, menu.ids.toSet())
                assertEquals(selected.folderId, menu.selectedId)
                assertEquals(true, menu.select(selected))
            }
        }
    }
}
