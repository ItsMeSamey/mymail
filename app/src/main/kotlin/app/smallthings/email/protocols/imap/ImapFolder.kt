package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.Part
import java.io.IOException
import java.util.Date
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag

interface ImapFolder {
    val serverId: String
    val mode: OpenMode?
    val messageCount: Int
    val isOpen: Boolean

    @Throws(MessagingException::class)
    fun exists(): Boolean

    @Throws(MessagingException::class)
    fun open(mode: OpenMode)

    fun close()

    fun getUidValidity(): Long?

    val supportsUidPlus: Boolean get() = true

    fun getMessage(uid: String): ImapMessage

    @Throws(MessagingException::class)
    fun getUidFromMessageId(messageId: String): String?

    @Throws(MessagingException::class)
    fun deleteDraftIfIdentityMatches(messageId: String, expectedUid: String) {
        throw MessagingException("Guarded draft deletion is unsupported")
    }

    @Throws(MessagingException::class)
    fun getUniqueUidFromMessageId(messageId: String): String? {
        throw MessagingException("Draft identity lookup is unsupported")
    }

    @Throws(MessagingException::class)
    fun getMessages(
        start: Int,
        end: Int,
        earliestDate: Date?,
        listener: MessageRetrievalListener<ImapMessage>?,
    ): List<ImapMessage>

    @Throws(IOException::class, MessagingException::class)
    fun areMoreMessagesAvailable(indexOfOldestMessage: Int, earliestDate: Date?): Boolean

    @Throws(MessagingException::class)
    suspend fun fetch(
        messages: List<ImapMessage>,
        fetchProfile: FetchProfile,
        listener: FetchListener?,
        maxDownloadSize: Int,
    )

    @Throws(MessagingException::class)
    fun fetchPart(
        message: ImapMessage,
        part: Part,
        bodyFactory: BodyFactory,
        maxDownloadSize: Int,
    )

    @Throws(MessagingException::class)
    fun search(
        queryString: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String>

    /** Requires an explicit, well-formed UID SEARCH response, including for zero matches. */
    @Throws(MessagingException::class)
    fun searchStrict(queryString: String, performFullTextSearch: Boolean): List<String> =
        throw MessagingException("Strict UID search unavailable")

    @Throws(MessagingException::class)
    fun appendMessages(messages: List<Message>): Map<String, String>?

    @Throws(MessagingException::class)
    fun setFlagsForAllMessages(flags: Set<Flag>, value: Boolean)

    @Throws(MessagingException::class)
    fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean)

    @Throws(MessagingException::class)
    fun copyMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>?

    @Throws(MessagingException::class)
    fun moveMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>?

    fun copyWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? =
        throw MessagingException("IMAP copy receipt unavailable")

    fun moveWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? =
        throw MessagingException("IMAP move receipt unavailable")

    @Throws(MessagingException::class)
    fun deleteMessages(messages: List<ImapMessage>)

    @Throws(MessagingException::class)
    fun deleteAllMessages()

    @Throws(MessagingException::class)
    fun expunge()

    @Throws(MessagingException::class)
    fun expungeUids(uids: List<String>)

    /**
     * Creates this folder on the IMAP server.
     *
     * @throws MessagingException when fails to create folder on IMAP server.
     */
    @Throws(MessagingException::class)
    fun create(folderType: FolderType = FolderType.REGULAR): Boolean

    fun create(folderType: FolderType, beforeCommand: () -> Unit): Boolean {
        beforeCommand()
        return create(folderType)
    }
}

data class ImapMoveReceipt(val uidValidity: Long, val uidMapping: Map<String, String>) {
    internal fun completeMappingFor(messages: List<ImapMessage>): Map<String, String>? =
        uidMapping.takeIf { uidValidity > 0 && it.keys == messages.mapTo(mutableSetOf()) { message -> message.uid } }

    internal companion object {
        // UIDVALIDITY is always nonzero on the wire.
        val unusable = ImapMoveReceipt(0L, emptyMap())
    }
}

/** Only a returned header or BODYSTRUCTURE, never an unsolicited FLAGS update, acknowledges this fetch. */
internal interface SectionReceiptListener : FetchListener

interface FetchListener {
    suspend fun onFetchResponse(message: ImapMessage, isFirstResponse: Boolean)
}
