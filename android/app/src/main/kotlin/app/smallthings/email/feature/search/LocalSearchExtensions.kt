@file:JvmName("LocalSearchExtensions")

package app.smallthings.email.legacy.search

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.LocalMessageSearchType
import app.smallthings.email.feature.search.legacy.AccountSearchPredicate
import app.smallthings.email.feature.search.legacy.UnifiedFolderSelection

val LocalMessageSearch.isUnified: Boolean
    get() = type is LocalMessageSearchType.Unified

/**
 * The role of the folders a unified search shows, or `null` if this isn't a unified search of a special folder.
 */
val LocalMessageSearch.unifiedFolderRole: FolderRole?
    get() = ((type as? LocalMessageSearchType.Unified)?.folder as? UnifiedFolderSelection.Special)?.role

val LocalMessageSearch.isNewMessages: Boolean
    get() = type == LocalMessageSearchType.NewMessages

val LocalMessageSearch.isSingleAccount: Boolean
    get() = accountIds.size == 1

val LocalMessageSearch.isSingleFolder: Boolean
    get() = isSingleAccount && folderIds.size == 1

/**
 * Returns the conditions to run this search against [account]'s messages, or `null` if the account doesn't take part.
 *
 * @see LocalMessageSearch.conditionsForAccount
 */
internal fun LocalMessageSearch.conditionsFor(
    account: LegacyAccount,
    outboxFolderManager: OutboxFolderManager,
): AccountSearchPredicate? = conditionsForAccount { role ->
    account.folderIdFor(role, outboxFolderManager)
}

/**
 * Returns the ID of this account's folder with the given [role], or `null` if the account doesn't have one.
 */
fun LegacyAccount.folderIdFor(role: FolderRole, outboxFolderManager: OutboxFolderManager): Long? {
    return if (role == FolderRole.OUTBOX) {
        outboxFolderManager.getOutboxFolderIdSync(id).takeIf { it != -1L }
    } else configuredFolderId(role)
}

fun LegacyAccount.configuredFolderId(role: FolderRole): Long? {
    return when (role) {
        FolderRole.INBOX -> inboxFolderId
        FolderRole.OUTBOX -> null
        FolderRole.SENT -> sentFolderId
        FolderRole.TRASH -> trashFolderId
        FolderRole.DRAFTS -> draftsFolderId
        FolderRole.ARCHIVE -> archiveFolderId
        FolderRole.SPAM -> spamFolderId
    }
}

/**
 * Returns the ID of each account's folder with the given [role], leaving out accounts that don't have one.
 */
fun LegacyAccountManager.folderIdsFor(
    role: FolderRole,
    outboxFolderManager: OutboxFolderManager,
): Map<AccountId, Long> {
    return findAll()
        .mapNotNull { account -> account.folderIdFor(role, outboxFolderManager)?.let { account.id to it } }
        .toMap()
}

@JvmName("getLegacyAccountsFromLocalSearch")
fun LocalMessageSearch.getLegacyAccounts(accountManager: LegacyAccountManager): List<LegacyAccount> {
    val accounts = accountManager.findAll()
    return if (searchAllAccounts()) {
        accounts
    } else {
        val searchAccountIds = accountIds.toSet()
        accounts.filter { it.id in searchAccountIds }
    }
}

fun LocalMessageSearch.getLegacyAccountUuids(accountManager: LegacyAccountManager): List<String> {
    return getLegacyAccounts(accountManager).map { it.id.toString() }
}
