package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState

fun SpecialFolderOptions.toFormState(): FormState {
    return FormState(
        archiveSpecialFolderOptions = archiveSpecialFolderOptions,
        draftsSpecialFolderOptions = draftsSpecialFolderOptions,
        sentSpecialFolderOptions = sentSpecialFolderOptions,
        spamSpecialFolderOptions = spamSpecialFolderOptions,
        trashSpecialFolderOptions = trashSpecialFolderOptions,

        selectedArchiveSpecialFolderOption = archiveSpecialFolderOptions.first(),
        selectedDraftsSpecialFolderOption = draftsSpecialFolderOptions.first(),
        selectedSentSpecialFolderOption = sentSpecialFolderOptions.first(),
        selectedSpamSpecialFolderOption = spamSpecialFolderOptions.first(),
        selectedTrashSpecialFolderOption = trashSpecialFolderOptions.first(),
    )
}
