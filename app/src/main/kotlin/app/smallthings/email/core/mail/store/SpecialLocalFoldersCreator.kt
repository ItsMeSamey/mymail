package app.smallthings.email.legacy.mailstore

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection

class SpecialLocalFoldersCreator(private val localStoreProvider: LocalStoreProvider) {
    /**
     * Prepares the real store before a new account is visible. A failed preference commit can leave a
     * prepared store behind, so a retry reuses the existing local roles without deleting or duplicating data.
     */
    fun prepareNewAccount(account: LegacyAccount): LegacyAccount =
        localStoreProvider.withUnpublishedStore(account.id) { store ->
            store.database.execute(true) { database ->
                val pop3 = account.incomingServerSettings.type == Protocols.POP3
                val ids = ThreadHeaderBackend.prepare(database, create = true, pop3 = pop3)
                if (!pop3) account else account.copy(
                    draftsFolderId = ids[1], draftsFolderSelection = SpecialFolderSelection.MANUAL,
                    sentFolderId = ids[2], sentFolderSelection = SpecialFolderSelection.MANUAL,
                    trashFolderId = ids[3], trashFolderSelection = SpecialFolderSelection.MANUAL,
                )
            }
        }
}
