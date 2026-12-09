package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import org.junit.Test

class SpecialFoldersSelectionTest {

    @Test
    fun `should change archive folder on ArchiveFolderChanged`() {
        val folder = createFolder("archiveFolder")

        val result = FORM_STATE.select(FormEvent.ArchiveFolderChanged(folder))

        assertThat(result).isEqualTo(FORM_STATE.copy(selectedArchiveSpecialFolderOption = folder))
    }

    @Test
    fun `should change drafts folder on DraftsFolderChanged`() {
        val folder = createFolder("draftsFolder")

        val result = FORM_STATE.select(FormEvent.DraftsFolderChanged(folder))

        assertThat(result).isEqualTo(FORM_STATE.copy(selectedDraftsSpecialFolderOption = folder))
    }

    @Test
    fun `should change sent folder on SentFolderChanged`() {
        val folder = createFolder("sentFolder")

        val result = FORM_STATE.select(FormEvent.SentFolderChanged(folder))

        assertThat(result).isEqualTo(FORM_STATE.copy(selectedSentSpecialFolderOption = folder))
    }

    @Test
    fun `should change spam folder on SpamFolderChanged`() {
        val folder = createFolder("spamFolder")

        val result = FORM_STATE.select(FormEvent.SpamFolderChanged(folder))

        assertThat(result).isEqualTo(FORM_STATE.copy(selectedSpamSpecialFolderOption = createFolder("spamFolder")))
    }

    @Test
    fun `should change trash folder on TrashFolderChanged`() {
        val folder = createFolder("trashFolder")

        val result = FORM_STATE.select(FormEvent.TrashFolderChanged(folder))

        assertThat(result).isEqualTo(FORM_STATE.copy(selectedTrashSpecialFolderOption = folder))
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
