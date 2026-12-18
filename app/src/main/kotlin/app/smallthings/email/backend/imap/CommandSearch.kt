package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.core.common.mail.Flag

internal class CommandSearch(private val imapStore: ImapStore) {

    fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        search(folderServerId, query, null, null, fullText, strict = true)

    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
        strict: Boolean = false,
    ): MailboxSearchResult = imapStore.selected(folderServerId, Selected.SEARCH) {
        val matches = if (strict) searchStrict(requireNotNull(query), performFullTextSearch)
            else this.search(query, requiredFlags, forbiddenFlags, performFullTextSearch)
        MailboxSearchResult(FolderDownloadPlan.newestImapIdsFirst(matches), getUidValidity())
    }
}
