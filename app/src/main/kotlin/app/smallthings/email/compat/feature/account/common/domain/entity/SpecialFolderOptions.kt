package app.smallthings.email.compat.feature.account.common.domain.entity

data class SpecialFolderOptions(
    val automaticSelectionComplete: Boolean,
    val archiveSpecialFolderOptions: List<SpecialFolderOption>,
    val draftsSpecialFolderOptions: List<SpecialFolderOption>,
    val sentSpecialFolderOptions: List<SpecialFolderOption>,
    val spamSpecialFolderOptions: List<SpecialFolderOption>,
    val trashSpecialFolderOptions: List<SpecialFolderOption>,
)
