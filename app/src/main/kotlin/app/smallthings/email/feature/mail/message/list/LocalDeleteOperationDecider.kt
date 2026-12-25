package app.smallthings.email.feature.mail.message.list

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId

// TODO move to sync or message use case
/**
 * Decides whether deleting a message in the app moves it to the trash folder or deletes it immediately.
 *
 * Note: This only applies to local messages. What remote operation is performed when deleting a message is controlled
 * by [LegacyAccount.deletePolicy].
 */
interface LocalDeleteOperationDecider {
    /**
     * Returns `true` if messages in the given folder should be deleted immediately
     * rather than moved to the trash folder.
     *
     * @param accountId The [AccountId] the message belongs to.
     * @param folderId The ID of the folder the message is being deleted from.
     */
    fun isDeleteImmediately(accountId: AccountId, folderId: Long): Boolean
}


/** Native local deletion rule. Provider delete policy is evaluated separately. */
internal fun LegacyAccount.deletesImmediatelyFrom(folderId: Long): Boolean =
    !hasTrashFolder() || folderId == trashFolderId || folderId == spamFolderId

/**
 * Provides a unique prefix string for generating local message UIDs.
 *
 * Implementations should guarantee that the returned prefix is consistent and unique
 * within the context where it will be used, typically per account or per application instance.
 */
interface LocalMessageUidPrefixProvider {
    /**
     * Returns the unique prefix string used for generating local message UIDs.
     *
     * @return The prefix string to be used when creating unique identifiers for locally stored messages.
     */
    fun get(): String
}
