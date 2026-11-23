package app.smallthings.email.feature.search.legacy

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole

/**
 * This class is basically a wrapper around a LocalSearch. It allows to expose it as an account.
 * This is a meta-account containing all the messages that match the search.
 */
class SearchAccount(
    val id: AccountId,
    search: LocalMessageSearch,
    val name: String,
    val email: String,
) {
    val relatedSearch: LocalMessageSearch = search

    companion object {
        @JvmStatic
        fun createUnifiedInboxSearch(
            title: String,
            detail: String,
        ): SearchAccount {
            val tmpSearch = LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX)

            return SearchAccount(
                id = UnifiedAccountId,
                search = tmpSearch,
                name = title,
                email = detail,
            )
        }
    }
}
