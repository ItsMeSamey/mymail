package app.smallthings.email.legacy.mailstore

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection

/** An imported server ID belongs to this choice until the folder list resolves it or the user replaces it. */
data class SpecialFolderAssignment(
    val folderId: Long?,
    val selection: SpecialFolderSelection,
    val importedServerId: String? = null,
)

fun LegacyAccount.specialFolderAssignment(type: FolderType): SpecialFolderAssignment = when (type) {
    FolderType.ARCHIVE -> SpecialFolderAssignment(archiveFolderId, archiveFolderSelection, importedArchiveFolder)
    FolderType.DRAFTS -> SpecialFolderAssignment(draftsFolderId, draftsFolderSelection, importedDraftsFolder)
    FolderType.SENT -> SpecialFolderAssignment(sentFolderId, sentFolderSelection, importedSentFolder)
    FolderType.SPAM -> SpecialFolderAssignment(spamFolderId, spamFolderSelection, importedSpamFolder)
    FolderType.TRASH -> SpecialFolderAssignment(trashFolderId, trashFolderSelection, importedTrashFolder)
    else -> throw AssertionError("Unsupported: $type")
}

fun LegacyAccount.withSpecialFolderAssignment(type: FolderType, assignment: SpecialFolderAssignment): LegacyAccount =
    when (type) {
        FolderType.ARCHIVE -> copy(
            archiveFolderId = assignment.folderId,
            archiveFolderSelection = assignment.selection,
            importedArchiveFolder = assignment.importedServerId,
        )
        FolderType.DRAFTS -> copy(
            draftsFolderId = assignment.folderId,
            draftsFolderSelection = assignment.selection,
            importedDraftsFolder = assignment.importedServerId,
        )
        FolderType.SENT -> copy(
            sentFolderId = assignment.folderId,
            sentFolderSelection = assignment.selection,
            importedSentFolder = assignment.importedServerId,
        )
        FolderType.SPAM -> copy(
            spamFolderId = assignment.folderId,
            spamFolderSelection = assignment.selection,
            importedSpamFolder = assignment.importedServerId,
        )
        FolderType.TRASH -> copy(
            trashFolderId = assignment.folderId,
            trashFolderSelection = assignment.selection,
            importedTrashFolder = assignment.importedServerId,
        )
        else -> throw AssertionError("Unsupported: $type")
    }
