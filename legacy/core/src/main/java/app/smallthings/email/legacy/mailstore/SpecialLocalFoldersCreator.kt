package app.smallthings.email.legacy.mailstore

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.toDatabaseFolderType
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mailstore.folder.OutboxFolderStorage
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection

private const val TAG = "SpecialLocalFoldersCreator"

class SpecialLocalFoldersCreator(
    private val accountManager: LegacyAccountManager,
    private val localStoreProvider: LocalStoreProvider,
    private val outboxFolderManager: OutboxFolderManager,
) {
    // TODO: When rewriting the account setup code make sure this method is only called once. Until then this can be
    //  called multiple times and we have to make sure folders are only created once.
    suspend fun createSpecialLocalFolders(accountId: AccountId) {
        Log.d(TAG, "Creating special local folders")

        var account = accountManager.findById(accountId) ?: return
        val localStore = localStoreProvider.getInstance(accountId)

        outboxFolderManager.getOutboxFolderId(accountId = accountId, createIfMissing = true)

        if (account.isPop3()) {
            if (account.draftsFolderId == null) {
                val draftsFolderId = localStore.createLocalFolder(DRAFTS_FOLDER_NAME, FolderType.DRAFTS)
                account = account.copy(
                    draftsFolderId = draftsFolderId,
                    draftsFolderSelection = SpecialFolderSelection.MANUAL,
                )
            } else {
                Log.d(TAG, "Drafts folder was already set up")
            }

            if (account.sentFolderId == null) {
                val sentFolderId = localStore.createLocalFolder(SENT_FOLDER_NAME, FolderType.SENT)
                account = account.copy(
                    sentFolderId = sentFolderId,
                    sentFolderSelection = SpecialFolderSelection.MANUAL,
                )
            } else {
                Log.d(TAG, "Sent folder was already set up")
            }

            if (account.trashFolderId == null) {
                val trashFolderId = localStore.createLocalFolder(TRASH_FOLDER_NAME, FolderType.TRASH)
                account = account.copy(
                    trashFolderId = trashFolderId,
                    trashFolderSelection = SpecialFolderSelection.MANUAL,
                )
            } else {
                Log.d(TAG, "Trash folder was already set up")
            }

            saveLocalSpecialFolders(account)
        }
    }

    /**
     * Prepares the real store before an imported account is visible. A failed preference commit can leave a
     * prepared store behind, so a retry reuses the existing local roles without deleting or duplicating data.
     */
    internal fun prepareImportedAccount(account: LegacyAccount): LegacyAccount =
        localStoreProvider.withUnpublishedStore(account.id) { store ->
            store.database.execute(true) { database ->
                OutboxFolderStorage.getOrCreate(store, createIfMissing = true)
                if (account.isPop3()) {
                    account.copy(
                        draftsFolderId = findOrCreateLocalFolder(store, database, DRAFTS_FOLDER_NAME, FolderType.DRAFTS),
                        draftsFolderSelection = SpecialFolderSelection.MANUAL,
                        sentFolderId = findOrCreateLocalFolder(store, database, SENT_FOLDER_NAME, FolderType.SENT),
                        sentFolderSelection = SpecialFolderSelection.MANUAL,
                        trashFolderId = findOrCreateLocalFolder(store, database, TRASH_FOLDER_NAME, FolderType.TRASH),
                        trashFolderSelection = SpecialFolderSelection.MANUAL,
                    )
                } else {
                    account
                }
            }
        }

    private fun findOrCreateLocalFolder(
        store: LocalStore,
        database: SQLiteDatabase,
        name: String,
        type: FolderType,
    ): Long {
        val existing = database.rawQuery(
            "SELECT id FROM folders WHERE local_only = 1 AND type = ? ORDER BY id LIMIT 1",
            arrayOf(type.toDatabaseFolderType()),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        return existing ?: store.createLocalFolder(name, type).also { id ->
            check(id > 0) { "Could not prepare imported account folder" }
        }
    }

    /**
     * Saves the local special folders of [account] onto the latest version of the account.
     *
     * [account] was read before creating the folders, so saving it as a whole could undo changes made in the meantime.
     */
    private fun saveLocalSpecialFolders(account: LegacyAccount) {
        accountManager.updateSync(account.id) { latestAccount ->
            latestAccount.copy(
                draftsFolderId = account.draftsFolderId,
                draftsFolderSelection = account.draftsFolderSelection,
                sentFolderId = account.sentFolderId,
                sentFolderSelection = account.sentFolderSelection,
                trashFolderId = account.trashFolderId,
                trashFolderSelection = account.trashFolderSelection,
            )
        }
    }

    private fun LegacyAccount.isPop3() = incomingServerSettings.type == Protocols.POP3

    companion object {
        private const val DRAFTS_FOLDER_NAME = "Drafts"
        private const val SENT_FOLDER_NAME = "Sent"
        private const val TRASH_FOLDER_NAME = "Trash"
    }
}
