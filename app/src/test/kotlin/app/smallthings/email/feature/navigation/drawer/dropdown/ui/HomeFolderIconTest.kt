package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeFolderIconTest {
    @Test
    fun accountAndUnifiedSpecialFoldersUseTheSameNativeIconCodes() {
        val regular = MailDisplayFolder(
            AccountIdFactory.of("00000000-0000-4000-8000-000000000001"),
            Folder(1, "Example", FolderType.REGULAR, false), false, 0, 0, "/",
        )
        fun check(type: FolderType, role: FolderRole, code: Int) {
            assertEquals(code, folderIconCode(regular.copy(folder = regular.folder.copy(type = type))))
            assertEquals(code, folderIconCode(UnifiedDisplayFolder(role, 0, 0)))
        }
        check(FolderType.INBOX, FolderRole.INBOX, 1)
        check(FolderType.OUTBOX, FolderRole.OUTBOX, 2)
        check(FolderType.SENT, FolderRole.SENT, 3)
        check(FolderType.TRASH, FolderRole.TRASH, 4)
        check(FolderType.DRAFTS, FolderRole.DRAFTS, 5)
        check(FolderType.ARCHIVE, FolderRole.ARCHIVE, 6)
        check(FolderType.SPAM, FolderRole.SPAM, 7)
        assertEquals(0, folderIconCode(regular))
        assertEquals(0, folderIconCode(object : DisplayFolder by regular {}))
    }
}
