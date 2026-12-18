package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Role
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import org.junit.Test

class SpecialFoldersSelectionTest {

    @Test
    fun `selecting an offered folder updates only its role`() {
        for (role in Role.entries) {
            val folder = createFolder(role.name.lowercase() + "Folder")
            val proposed = FormEvent(role, folder)
            assertThat(FORM_STATE.select(proposed).selections).isEqualTo(
                FORM_STATE.selections.mapIndexed { index, old -> if (index == role.ordinal) folder else old },
            )
        }
    }

    private companion object {
        val FORM_STATE = FormState(SpecialFolderOptions(
            automaticSelectionComplete = false,
            archiveSpecialFolderOptions = listOf(SpecialFolderOption.None(true), createFolder("archiveFolder")),
            draftsSpecialFolderOptions = listOf(SpecialFolderOption.None(true), createFolder("draftsFolder")),
            sentSpecialFolderOptions = listOf(SpecialFolderOption.None(true), createFolder("sentFolder")),
            spamSpecialFolderOptions = listOf(SpecialFolderOption.None(true), createFolder("spamFolder")),
            trashSpecialFolderOptions = listOf(SpecialFolderOption.None(true), createFolder("trashFolder")),
        ))

        fun createFolder(folderName: String): SpecialFolderOption {
            return SpecialFolderOption.Regular(
                RemoteFolder(
                    serverId = FolderServerId(folderName),
                    displayName = folderName,
                    type = FolderType.REGULAR,
                ),
            )
        }
    }
}
