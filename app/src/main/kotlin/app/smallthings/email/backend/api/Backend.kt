package app.smallthings.email.legacy.backend.api

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderPathDelimiter
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.Part
import java.util.Date
import kotlinx.coroutines.Job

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
    fun downloadSearchPage(page: SearchPage) {
        throw MessagingException("Remote search is unsupported")
    }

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
    ): MailboxSearchResult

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

/** The existing list listener pages via subList. Keep its account and
 * mailbox evidence attached to every slice, not in a mutable cache. */
class SearchPage(
    val account: String, val folderId: Long, val serverId: String, val epoch: Long,
    private val ids: List<String>, private val current: () -> Boolean,
) : AbstractList<String>(), RandomAccess {
    override val size: Int get() = ids.size
    override fun get(index: Int): String = ids[index]
    override fun subList(fromIndex: Int, toIndex: Int): SearchPage = withIds(ids.subList(fromIndex, toIndex))
    internal fun withIds(keys: List<String>) = SearchPage(account, folderId, serverId, epoch, keys, current)

    fun checkCurrent() {
        if (!current()) throw MessagingException("Mailbox identity changed")
    }
}

/** Journal the submission boundary and COPYUID response before a retryable follow-up. */
interface ImapTransferJournal {
    fun submitting()
    fun acknowledged(uidValidity: Long?, mapping: Map<String, String>, withoutUidMap: Boolean)
    fun acknowledgedWithoutFlagTarget() = acknowledged(null, emptyMap(), false)
}

interface BackendPusher {
    fun start()
    fun updateFolders(folderServerIds: Collection<String>)
    fun stop()
    fun reconnect()
}

interface BackendPusherCallback {
    fun onPushEvent(folderServerId: String, lifetime: Job)
    fun onPushError(exception: Exception)
    suspend fun onPushNotSupported()
}

data class FolderInfo(
    val serverId: String,
    val name: String,
    val type: FolderType,
    val folderPathDelimiter: FolderPathDelimiter? = null,
    val fallbackInbox: Boolean = false,
)

/** Snapshot local dates/identities at the protocol's original point, before network callbacks. */
internal class LocalSyncMessages(private val folder: BackendFolder, private val config: SyncConfig) {
    private val earliestTimestamp = config.earliestPollDate?.time
    private val effectiveDates = earliestTimestamp?.let { folder.getAllMessagesAndEffectiveDates() }

    private val serverIds: Set<String> = when {
        !config.syncRemoteDeletions -> emptySet()
        effectiveDates != null -> effectiveDates.keys
        else -> folder.getMessageServerIds()
    }

    // Both protocol adapters use the same sequence window and reconciliation policy. Keep
    // opaque POP IDs and the original message objects on the JVM; never coerce them to IMAP UIDs.
    fun <M : Message> headers(
        folderId: String,
        count: Int,
        listener: SyncListener,
        fetch: (Int, Int) -> List<M>,
        probeEarlier: (Int) -> Boolean,
        observe: (M, Boolean) -> Unit = { _, _ -> },
    ): List<M> {
        val start = FolderDownloadPlan.pollStart(count, folder.visibleLimit, config.defaultVisibleLimit)
        if (start == 0) throw Exception("Message count $count for folder $folderId")

        val retained = ArrayList<M>()
        val seen = HashSet<String?>()
        if (count > 0) {
            listener.syncHeadersStarted(folderId)
            val messages = fetch(start, count)
            val total = messages.size
            if (earliestTimestamp == null) retained.ensureCapacity(total)
            var completed = 0
            for (message in messages) {
                completed++
                listener.syncHeadersProgress(folderId, completed, total)
                val included = isWithinDateWindow(message.uid)
                observe(message, included)
                if (included) {
                    retained.add(message)
                    seen.add(message.uid)
                }
            }
            listener.syncHeadersFinished(folderId, completed, seen.size)
        }

        // Reconcile only a completed header pass. Preserve local iteration order and publish
        // removal callbacks only after the store has committed the entire batch.
        val unknown = folder.getMoreMessages() == BackendFolder.MoreMessages.UNKNOWN
        val missing = if (serverIds.isEmpty()) emptyList() else serverIds.filterNot { it in seen }
        val removed = missing.isNotEmpty()
        if (removed) {
            folder.destroyMessages(missing)
            for (uid in missing) listener.syncRemovedMessage(folderId, uid)
        }
        FolderDownloadPlan.updatePage(folder, start, unknown, removed, probeEarlier)
        return retained
    }

    private fun isWithinDateWindow(serverId: String?): Boolean {
        val cutoff = earliestTimestamp ?: return true
        val date = effectiveDates?.get(serverId) ?: return true
        return date >= cutoff
    }
}

/** A definite identity conflict requires review. A missing server response can still be retried. */
internal class PendingMailboxChanged : MessagingException(
    "A queued mail action could not be confirmed. " +
        "Review the queued action in Folder settings before repeating it.",
)

/** One serial fetch pass. Both providers deliver callbacks inline, in response order. */
internal class PollBodies<M : Message>(
    private val folder: String,
    private val config: SyncConfig,
    private val listener: SyncListener,
    private val total: Int,
    private val pop3: Boolean,
    private val isOld: (M) -> Boolean,
) {
    val small = ArrayList<M>()
    val large = ArrayList<M>()
    private var completed = 0
    var downloaded = 0
        private set

    init {
        listener.syncProgress(folder, 0, total)
    }

    // The table comes from Rust once per process. No per-message JNI or retained native handles.
    fun envelope(message: M, first: Boolean = true) {
        try {
            val deleted = message.isSet(Flag.DELETED)
            val outside = !deleted && pop3 && message.olderThan(config.earliestPollDate)
            val limit = config.maximumAutoDownloadMessageSize
            val over = !deleted && !outside && limit > 0 && message.size > limit
            when (FolderDownloadPlan.pollAction(0, deleted, outside, over)) {
                0 -> progress(first)
                1 -> small.add(message)
                2 -> large.add(message)
                else -> error("Invalid envelope action")
            }
        } catch (e: Exception) {
            Log.e("PollBodies", e, "Could not classify fetched envelope")
        }
    }

    fun popState(message: M): MessageDownloadState {
        val limit = config.maximumAutoDownloadMessageSize
        val retr = message.isSet(Flag.X_DOWNLOADED_FULL)
        return when (FolderDownloadPlan.pollAction(16, retr, limit == 0, !retr && message.size < limit)) {
            0 -> MessageDownloadState.PARTIAL
            1 -> MessageDownloadState.FULL
            else -> error("Invalid POP3 download state")
        }
    }

    fun saved(message: M, first: Boolean = true, seen: Boolean = false) {
        val action = FolderDownloadPlan.pollAction(8, pop3, first, seen)
        if (action and 2 != 0) downloaded++
        progress(action and 1 != 0)
        listener.syncNewMessage(folder, message.uid, isOld(message))
    }

    fun progress(advance: Boolean = true) {
        if (advance) completed++
        listener.syncProgress(folder, completed, total)
    }
}

data class SyncConfig(
    val expungePolicy: ExpungePolicy,
    val earliestPollDate: Date?,
    val syncRemoteDeletions: Boolean,
    val maximumAutoDownloadMessageSize: Int,
    val defaultVisibleLimit: Int,
    val syncFlags: Set<Flag>,
) {
    enum class ExpungePolicy {
        IMMEDIATELY,
        MANUALLY,
        ON_POLL,
    }
}

interface SyncListener {
    fun syncStarted(folderServerId: String)

    fun syncAuthenticationSuccess()

    fun syncHeadersStarted(folderServerId: String)
    fun syncHeadersProgress(folderServerId: String, completed: Int, total: Int)
    fun syncHeadersFinished(folderServerId: String, totalMessagesInMailbox: Int, numNewMessages: Int)

    fun syncProgress(folderServerId: String, completed: Int, total: Int)
    fun syncNewMessage(folderServerId: String, messageServerId: String, isOldMessage: Boolean)
    fun syncRemovedMessage(folderServerId: String, messageServerId: String)
    fun syncFlagChanged(folderServerId: String, messageServerId: String)

    fun syncFinished(folderServerId: String)
    fun syncFailed(folderServerId: String, message: String, exception: Exception?)

    fun folderStatusChanged(folderServerId: String)
}
