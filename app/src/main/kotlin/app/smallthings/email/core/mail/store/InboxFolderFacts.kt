package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.search.sql.FolderSql

internal class InboxFolderFacts(
    val accountId: AccountId,
    val databaseId: Long,
    val isLocalOnly: Boolean,
    val lastChecked: Long,
    val moreMessages: MoreMessages,
)

/** Read the same per-account snapshot as LocalFolder.open, without constructing a mutable folder. */
internal fun LocalStore.readInboxFolderFacts(folderId: Long): InboxFolderFacts = database.execute(false) { db ->
    db.rawQuery(FolderSql.INBOX_FACTS.sql, arrayOf(folderId.toString())).use { row ->
        if (!row.moveToFirst() || row.isNull(0)) {
            throw MessagingException("LocalFolder.open(): Folder not found: null ($folderId)", true)
        }

        // Do not decode the unused folder columns. For retained fields keep the legacy failure order.
        val id = row.getLong(0)
        val lastChecked = row.getLong(2)
        val moreMessages = MoreMessages.fromDatabaseName(row.getString(3))
        val localOnly = row.getInt(1) == 1
        FolderType.fromDatabaseValue(row.getString(4))
        InboxFolderFacts(accountId, id, localOnly, lastChecked, moreMessages)
    }
}
