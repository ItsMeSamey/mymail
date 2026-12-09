package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.FolderDownloadPlan
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.core.common.mail.Flag

internal class CommandSearch(private val imapStore: ImapStore) {

    fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)
            val matches = FolderDownloadPlan.newestImapFirst(folder.searchStrict(query, fullText))
            return MailboxSearchResult(matches.map { it.uid }, folder.getUidValidity())
        } finally {
            folder.close()
        }
    }

    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.open(OpenMode.READ_ONLY)

            val matches = folder.search(
                queryString = query,
                requiredFlags = requiredFlags,
                forbiddenFlags = forbiddenFlags,
                performFullTextSearch = performFullTextSearch,
            )
            return FolderDownloadPlan.newestImapFirst(matches).map { it.uid }
        } finally {
            folder.close()
        }
    }
}
