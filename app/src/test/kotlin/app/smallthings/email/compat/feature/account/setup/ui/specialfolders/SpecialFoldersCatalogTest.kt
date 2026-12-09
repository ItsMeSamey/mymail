package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import kotlin.test.Test
import kotlinx.coroutines.test.runTest

class SpecialFoldersCatalogTest {

    @Test
    fun `should map folders to form state and assign selected folders`() = runTest {
        val specialOptions = SpecialFolderOptions(
            automaticSelectionComplete = true,
            archiveSpecialFolderOptions = createFolderList(
                SpecialFolderOption.Special(
                    remoteFolder = createRemoteFolder("archive1"),
                    isAutomatic = true,
                ),
            ),
            draftsSpecialFolderOptions = createFolderList(
                SpecialFolderOption.Special(
                    remoteFolder = createRemoteFolder("drafts1"),
                    isAutomatic = true,
                ),
            ),
            sentSpecialFolderOptions = createFolderList(
                SpecialFolderOption.Special(
                    remoteFolder = createRemoteFolder("sent1"),
                    isAutomatic = true,
                ),
            ),
            spamSpecialFolderOptions = createFolderList(
                SpecialFolderOption.Special(
                    remoteFolder = createRemoteFolder("spam1"),
                    isAutomatic = true,
                ),
            ),
            trashSpecialFolderOptions = createFolderList(
                SpecialFolderOption.Special(
                    remoteFolder = createRemoteFolder("trash1"),
                    isAutomatic = true,
                ),
            ),
        )

        val result = SpecialFoldersContract.FormState(specialOptions)

        assertThat(result).isEqualTo(
            SpecialFoldersContract.FormState(
                options = specialOptions,

                selectedArchiveSpecialFolderOption = specialOptions.archiveSpecialFolderOptions.first(),
                selectedDraftsSpecialFolderOption = specialOptions.draftsSpecialFolderOptions.first(),
                selectedSentSpecialFolderOption = specialOptions.sentSpecialFolderOptions.first(),
                selectedSpamSpecialFolderOption = specialOptions.spamSpecialFolderOptions.first(),
                selectedTrashSpecialFolderOption = specialOptions.trashSpecialFolderOptions.first(),
            ),
        )
    }

    @Test
    fun `should map folders to form state and not assign selected folders when there is none automatic`() {
        val specialFolderOptions = SpecialFolderOptions(
            automaticSelectionComplete = false,
            archiveSpecialFolderOptions = createFolderList(SpecialFolderOption.None(isAutomatic = true)),
            draftsSpecialFolderOptions = createFolderList(SpecialFolderOption.None(isAutomatic = true)),
            sentSpecialFolderOptions = createFolderList(SpecialFolderOption.None(isAutomatic = true)),
            spamSpecialFolderOptions = createFolderList(SpecialFolderOption.None(isAutomatic = true)),
            trashSpecialFolderOptions = createFolderList(SpecialFolderOption.None(isAutomatic = true)),
        )

        val result = SpecialFoldersContract.FormState(specialFolderOptions)

        assertThat(result).isEqualTo(
            SpecialFoldersContract.FormState(
                options = specialFolderOptions,

                selectedArchiveSpecialFolderOption = specialFolderOptions.archiveSpecialFolderOptions.first(),
                selectedDraftsSpecialFolderOption = specialFolderOptions.draftsSpecialFolderOptions.first(),
                selectedSentSpecialFolderOption = specialFolderOptions.sentSpecialFolderOptions.first(),
                selectedSpamSpecialFolderOption = specialFolderOptions.spamSpecialFolderOptions.first(),
                selectedTrashSpecialFolderOption = specialFolderOptions.trashSpecialFolderOptions.first(),
            ),
        )
    }

    @Test
    fun `an incomplete catalog stays attached while only its missing role uses the empty suggestion`() {
        val available = createFolderList(SpecialFolderOption.Special(true, createRemoteFolder("Sent")))
        val options = SpecialFolderOptions(false, emptyList(), emptyList(), available, emptyList(), emptyList())
        val state = SpecialFoldersContract.FormState(options)
        assertThat(state.options === options).isEqualTo(true)
        assertThat(state.selectedSentSpecialFolderOption).isEqualTo(available.first())
        assertThat(state.selectedDraftsSpecialFolderOption).isEqualTo(SpecialFolderOption.None(true))
        val rejected = state.select(SpecialFoldersContract.FormEvent.DraftsFolderChanged(available.first()))
        assertThat(rejected === state).isEqualTo(true)
    }

    private companion object {
        fun createRemoteFolder(name: String): RemoteFolder {
            return RemoteFolder(
                serverId = FolderServerId(name),
                displayName = name,
                type = FolderType.REGULAR,
            )
        }

        fun createFolderList(automaticSpecialFolderOption: SpecialFolderOption): List<SpecialFolderOption> {
            return listOf(
                automaticSpecialFolderOption,
                SpecialFolderOption.None(),
                SpecialFolderOption.Regular(createRemoteFolder("regular1")),
            )
        }
    }
}
