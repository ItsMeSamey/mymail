package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.ui.folder.drawableResource
import app.smallthings.email.compat.legacy.ui.folder.folderDrawable
import app.smallthings.email.core.android.testing.mvi.BaseFakeViewModel
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.display.DisplayFolder
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Effect
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Event
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.ViewModel
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertEquals
import org.junit.Test

internal fun recordHomeDropdownFrame(view: View, name: String) {
    val configured = System.getProperty("emailGraphicsEvidenceDir") ?: return
    val directory = Paths.get(configured)
    require(directory.isAbsolute && Files.isDirectory(directory))
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        view.draw(Canvas(bitmap))
        Files.newOutputStream(directory.toRealPath().resolve("$name.png"), StandardOpenOption.CREATE_NEW).use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        bitmap.recycle()
    }
}

internal fun ViewGroup.choiceFooterCommand(): View =
    getChildAt(2).also { check(it.isClickable && !it.contentDescription.isNullOrEmpty()) }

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

internal object FakeData {

    const val DISPLAY_NAME = "Account Name"
    const val EMAIL_ADDRESS = "test@example.com"

    val UNIFIED_DISPLAY_ACCOUNT = UnifiedDisplayAccount(
        unreadMessageCount = 224,
        starredMessageCount = 42,
        hasError = false,
    )

    val MAIL_DISPLAY_ACCOUNT = MailDisplayAccount(
        id = ACCOUNT_ID,
        name = DISPLAY_NAME,
        email = EMAIL_ADDRESS,
        color = 0xffff0000.toInt(),
        avatar = Avatar.Monogram(
            accountId = ACCOUNT_ID,
            value = "AC",
        ),
        unreadMessageCount = 0,
        starredMessageCount = 0,
        hasError = false,
        hasAutoExpandFolder = false,
    )

    val FOLDER = Folder(
        id = 1,
        name = "Folder Name",
        type = FolderType.REGULAR,
        isLocalOnly = false,
    )

    val DISPLAY_FOLDER = MailDisplayFolder(
        accountId = ACCOUNT_ID,
        folder = FOLDER,
        unreadMessageCount = 14,
        starredMessageCount = 5,
    )

    val UNIFIED_FOLDER = UnifiedDisplayFolder(
        role = FolderRole.INBOX,
        unreadMessageCount = 123,
        starredMessageCount = 567,
    )

    fun createAccountList(): PersistentList<MailDisplayAccount> {
        val id1 = AccountIdFactory.of("00000000-0000-0000-0000-000000000001")
        val id2 = AccountIdFactory.of("00000000-0000-0000-0000-000000000002")
        val id3 = AccountIdFactory.of("00000000-0000-0000-0000-000000000003")
        return persistentListOf(
            MailDisplayAccount(
                id = id1,
                name = "job@example.com",
                email = "job@example.com",
                color = 0xff00ff00.toInt(),
                avatar = Avatar.Monogram(
                    accountId = id1,
                    value = "JD",
                ),
                unreadMessageCount = 2,
                starredMessageCount = 0,
                hasError = false,
                hasAutoExpandFolder = false,
            ),
            MailDisplayAccount(
                id = id2,
                name = "Jodie Doe",
                email = "jodie@example.com",
                color = 0xffff0000.toInt(),
                avatar = Avatar.Monogram(
                    accountId = id2,
                    value = "JO",
                ),
                unreadMessageCount = 12,
                starredMessageCount = 0,
                hasError = false,
                hasAutoExpandFolder = false,
            ),
            MailDisplayAccount(
                id = id3,
                name = "John Doe",
                email = "john@example.com",
                color = 0xff00ffff.toInt(),
                avatar = Avatar.Monogram(
                    accountId = id3,
                    value = "J",
                ),
                unreadMessageCount = 0,
                starredMessageCount = 0,
                hasError = false,
                hasAutoExpandFolder = false,
            ),
        )
    }

    fun createDisplayFolderList(hasUnifiedFolder: Boolean): PersistentList<DisplayFolder> {
        val folders = mutableListOf<DisplayFolder>()

        if (hasUnifiedFolder) {
            folders.add(UNIFIED_FOLDER)
        }

        folders.addAll(
            listOf(
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 2, name = "Inbox", type = FolderType.INBOX),
                    unreadMessageCount = 12,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 3, name = "Outbox", type = FolderType.OUTBOX),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 4, name = "Drafts", type = FolderType.DRAFTS),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 5, name = "Sent", type = FolderType.SENT),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 6, name = "Spam", type = FolderType.SPAM),
                    unreadMessageCount = 5,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 7, name = "Trash", type = FolderType.TRASH),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 8, name = "Archive", type = FolderType.ARCHIVE),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 9, name = "Work", type = FolderType.REGULAR),
                    unreadMessageCount = 3,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 10, name = "Personal", type = FolderType.REGULAR),
                    unreadMessageCount = 4,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 11, name = "Important", type = FolderType.REGULAR),
                    unreadMessageCount = 0,
                ),
                DISPLAY_FOLDER.copy(
                    folder = FOLDER.copy(id = 12, name = "Later", type = FolderType.REGULAR),
                    unreadMessageCount = 0,
                ),
            ),
        )

        return folders.toPersistentList()
    }
}

internal class FakeDrawerViewModel(
    initialState: State = State(),
) : BaseFakeViewModel<State, Event, Effect>(initialState), ViewModel

class FakeFeatureFlagProvider(
    private val isEnabled: Boolean = false,
) : FeatureFlagProvider {
    override fun provide(key: FeatureFlagKey): FeatureFlagResult {
        return if (isEnabled) {
            FeatureFlagResult.Enabled
        } else {
            FeatureFlagResult.Disabled
        }
    }
}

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
    fun openingReturnsTheSelectedPhysicalIdOrUnifiedRoleWithoutReencodingIt() {
        val owner = AccountIdFactory.of("00000000-0000-4000-8000-000000000001")
        val physical = FolderType.entries.mapIndexed { index, type ->
            MailDisplayFolder(owner, Folder((1L shl 53) + index, type.name, type, false), 2, 1)
        }
        val unified = FolderRole.entries.map { UnifiedDisplayFolder(it, 2, 1) }
        for (rows in listOf(physical, unified)) {
            val choices = rows.associateBy { it.folderId }
            for (selected in rows) FolderOpening().use { menu ->
                assertEquals(MenuChange.REFRESH,
                    menu.project(selected.accountId, selected.folderId, choices, false) { it.folderId })
                assertEquals(choices.keys, menu.ids.toSet())
                assertEquals(selected.folderId, menu.selectedId)
                assertEquals(selected.folderId, menu.ids.first())
                assertEquals(true, menu.select(selected))
                assertEquals(false, menu.select(selected))
            }
        }
    }
}
