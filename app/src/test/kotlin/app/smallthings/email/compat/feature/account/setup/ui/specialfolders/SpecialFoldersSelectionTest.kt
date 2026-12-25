package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Role
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.State
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import assertk.assertThat
import assertk.assertions.isEqualTo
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

class SpecialFoldersStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                formState = FormState(),
                isManualSetup = false,
                isSuccess = false,
                error = null,
                isLoading = true,
            ),
        )
    }

    @Test
    fun `should set default form values`() {
        val formState = FormState()

        assertThat(formState).isEqualTo(
            FormState(
                options = SpecialFolderOptions(false, emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
                selections = List(5) { SpecialFolderOption.None(true) },
            ),
        )
    }
}
