package app.smallthings.email.legacy.backend.api

import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter

/** IMAP mailbox epoch recorded when the folder listing is synchronized. */
const val IMAP_UID_VALIDITY = "imapUidValidity"

interface Backend {
    val supportsFlags: Boolean
    val supportsExpunge: Boolean
    val supportsMove: Boolean
    val supportsCopy: Boolean
    val supportsUpload: Boolean
    val supportsTrashFolder: Boolean
    val supportsSearchByDate: Boolean
    val supportsFolderSubscriptions: Boolean
    val isPushCapable: Boolean

    @Throws(MessagingException::class)
    fun refreshFolderList(): FolderPathDelimiter?

    // TODO: Add a way to cancel the sync process
    fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener)

    @Throws(MessagingException::class)
    fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    fun downloadMessageStructure(folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    /** Return fetched content only to the supplied publication owner. Never upsert the local message. */
    suspend fun fetchBoundCompleteMessage(
        folderServerId: String, messageServerId: String, imapUidValidity: Long?, publish: (Message) -> Unit,
    ) {
        throw UnsupportedOperationException("Bound message download is unavailable")
    }

    @Throws(MessagingException::class)
    fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean)

    /** Bind pending UID operations to their original IMAP mailbox incarnation. */
    fun forUidValidity(uidValidity: Long, journal: ImapTransferJournal? = null): Backend = throw MessagingException("Generation-bound replay is unavailable")

    @Throws(MessagingException::class)
    fun markAllAsRead(folderServerId: String)

    @Throws(MessagingException::class)
    fun expunge(folderServerId: String)

    @Throws(MessagingException::class)
    fun deleteMessages(folderServerId: String, messageServerIds: List<String>)

    @Throws(MessagingException::class)
    fun deleteAllMessages(folderServerId: String)

    @Throws(MessagingException::class)
    fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String>

    /** Search and mailbox generation from the same selected IMAP session. */
    @Throws(MessagingException::class)
    fun searchWithGeneration(folderServerId: String, query: String, fullText: Boolean): MailboxSearchResult =
        throw MessagingException("Generation-bound search unavailable")

    @Throws(MessagingException::class)
    fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory)

    @Throws(MessagingException::class)
    fun findByMessageId(folderServerId: String, messageId: String): String?

    /** Returns a UID only for an exact, unambiguous draft revision. A null return proves no match. */
    @Throws(MessagingException::class)
    fun findDraftByMessageId(folderServerId: String, messageId: String): String? {
        throw MessagingException("Draft identity lookup is unsupported")
    }

    /** Deletes this revision only while its exact identity still resolves to the expected UID. */
    @Throws(MessagingException::class)
    fun deleteDraftIfIdentityMatches(folderServerId: String, messageId: String, expectedUid: String) {
        throw MessagingException("Guarded draft deletion is unsupported")
    }

    @Throws(MessagingException::class)
    fun confirmDraftUpload(folderServerId: String, messageId: String, reportedUid: String?): String? {
        val confirmedUid = findDraftByMessageId(folderServerId, messageId)
        if (confirmedUid != null && reportedUid != null && confirmedUid != reportedUid) {
            throw MessagingException("Uploaded draft identity could not be confirmed")
        }
        return confirmedUid
    }

    @Throws(MessagingException::class)
    fun uploadMessage(folderServerId: String, message: Message): String?

    @Throws(MessagingException::class)
    fun sendMessage(message: Message)

    fun createPusher(callback: BackendPusherCallback): BackendPusher
}

data class MailboxSearchResult(val serverIds: List<String>, val uidValidity: Long?)

/** Journal the submission boundary and COPYUID response before a retryable follow-up. */
interface ImapTransferJournal {
    fun submitting()
    fun acknowledged(uidValidity: Long?, mapping: Map<String, String>, withoutUidMap: Boolean)
    fun acknowledgedWithoutFlagTarget() = acknowledged(null, emptyMap(), false)
}
