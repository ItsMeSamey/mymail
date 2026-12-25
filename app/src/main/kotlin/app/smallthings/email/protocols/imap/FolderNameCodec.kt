package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.ImapFetchExchange
import app.smallthings.email.backend.ImapFolderNameBackend
import app.smallthings.email.backend.MailBackend
import app.smallthings.email.backend.Receive
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketException
import java.nio.charset.MalformedInputException
import java.util.Date

internal object FolderNameCodec {
    fun encode(folderName: String, acceptUtf8Encoding: Boolean): String {
        if (acceptUtf8Encoding || folderName.isDirectAscii()) return folderName
        return checkNotNull(ImapFolderNameBackend.convert(folderName, encodeName = true))
    }

    @JvmStatic
    fun decode(encodedFolderName: String, acceptUtf8Encoding: Boolean): String {
        if (acceptUtf8Encoding || encodedFolderName.isDirectAscii()) return encodedFolderName
        return ImapFolderNameBackend.convert(encodedFolderName, encodeName = false) ?: throw MalformedInputException(1)
    }

    // A direct US-ASCII mailbox needs no byte or UTF-16 conversion in either direction.
    private fun String.isDirectAscii() = all { it in ' '..'~' && it != '&' }
}

/** Resolve either a stored relative ID or an already prefixed server ID without applying the wire codec. */
internal fun logicalImapMailboxName(serverId: String, combinedPrefix: String): String =
    if (serverId.equals(RealImapFolder.INBOX, ignoreCase = true) || serverId.startsWith(combinedPrefix)) serverId
    else combinedPrefix + serverId

internal object Capabilities {
    const val IDLE: String = "IDLE"
    const val CONDSTORE: String = "CONDSTORE"
    const val SASL_IR: String = "SASL-IR"
    const val AUTH_XOAUTH2: String = "AUTH=XOAUTH2"
    const val AUTH_OAUTHBEARER: String = "AUTH=OAUTHBEARER"
    const val AUTH_CRAM_MD5: String = "AUTH=CRAM-MD5"
    const val AUTH_PLAIN: String = "AUTH=PLAIN"
    const val AUTH_EXTERNAL: String = "AUTH=EXTERNAL"
    const val LOGINDISABLED: String = "LOGINDISABLED"
    const val NAMESPACE: String = "NAMESPACE"
    const val COMPRESS_DEFLATE: String = "COMPRESS=DEFLATE"
    const val ID: String = "ID"
    const val STARTTLS: String = "STARTTLS"
    const val SPECIAL_USE: String = "SPECIAL-USE"
    const val UID_PLUS: String = "UIDPLUS"
    const val LIST_EXTENDED: String = "LIST-EXTENDED"
    const val MOVE: String = "MOVE"
    const val ENABLE: String = "ENABLE"
    const val CREATE_SPECIAL_USE: String = "CREATE-SPECIAL-USE"
    const val UTF8_ACCEPT: String = "UTF8=ACCEPT"
}

internal object Commands {
    const val IDLE: String = "IDLE"
    const val NAMESPACE: String = "NAMESPACE"
    const val CAPABILITY: String = "CAPABILITY"
    const val COMPRESS_DEFLATE: String = "COMPRESS DEFLATE"
    const val STARTTLS: String = "STARTTLS"
    const val AUTHENTICATE_XOAUTH2: String = "AUTHENTICATE XOAUTH2"
    const val AUTHENTICATE_OAUTHBEARER: String = "AUTHENTICATE OAUTHBEARER"
    const val AUTHENTICATE_CRAM_MD5: String = "AUTHENTICATE CRAM-MD5"
    const val AUTHENTICATE_PLAIN: String = "AUTHENTICATE PLAIN"
    const val AUTHENTICATE_EXTERNAL: String = "AUTHENTICATE EXTERNAL"
    const val LOGIN: String = "LOGIN"
    const val LIST: String = "LIST"
    const val NOOP: String = "NOOP"
    const val UID_SEARCH: String = "UID SEARCH"
    const val UID_STORE: String = "UID STORE"
    const val UID_FETCH: String = "UID FETCH"
    const val UID_COPY: String = "UID COPY"
    const val UID_MOVE: String = "UID MOVE"
    const val UID_EXPUNGE: String = "UID EXPUNGE"
    const val ENABLE: String = "ENABLE UTF8=ACCEPT"
}

/** Associates streamed BODY data with its UID and section regardless of FETCH attribute order. */
internal class FetchBodyCallback(
    private val uids: Set<String>,
    private val section: String,
    private val allowPartial: Boolean,
    private val bodyFactory: BodyFactory,
    private val decode: (InputStream, BodyFactory) -> Any,
) : ImapResponseCallback, Closeable {
    class Candidate(val value: Any, val files: List<File>)

    private val deferred = mutableListOf<File>()
    private val unclaimed = mutableSetOf<File>()
    private object Unavailable
    private enum class Origin { ZERO, OTHER }
    private class BodyString(val value: String)

    // Bare NIL and a partial origin are syntax. The same characters in quoted strings are body bytes.
    fun decodeBodyAtom(list: ImapList, token: String): Any {
        if (pendingBody(list) < 0) return token
        return when (MailBackend.fetchStep(Receive.ATOM, 0, head = token)) {
            1 -> Unavailable
            2 -> Origin.ZERO
            3 -> Origin.OTHER
            else -> throw IOException("Invalid IMAP BODY value")
        }
    }

    fun decodeBodyString(list: ImapList, value: String): Any =
        if (pendingBody(list) >= 0) BodyString(value) else value

    override fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any? {
        val list = response.getKeyedValue("FETCH") as? ImapList ?: return null
        val body = pendingBody(list)
        if (body < 0) return null
        val uid = list.getKeyedValue("UID") as? String
        when (route(list, body, uid)) {
            0 -> { literal.skipRemaining(); return Unavailable }
            2 -> return decodeCandidate(literal)
            1 -> Unit
            else -> throw IOException("Invalid IMAP literal action")
        }

        // Preserve octets with bounded memory when UID follows a large literal.
        val file = File.createTempFile("imap-fetch", null, BinaryTempFileBody.getTempDirectory())
        deferred.add(file)
        file.outputStream().use { literal.copyTo(it) }
        return file
    }

    fun bodyFor(list: ImapList, uid: String): Candidate? {
        if (uid !in uids) return null
        val body = list.indices.lastOrNull { isBody(list, it) && route(list, it, uid) == 2 } ?: return null
        return when (val value = list.getOrNull(bodyValueIndex(list, body))) {
            null, Unavailable -> null
            is BodyString -> value.value.byteInputStream().use(::decodeCandidate)
            is File -> value.inputStream().use(::decodeCandidate)
            is Candidate -> value
            else -> null
        }
    }

    private fun decodeCandidate(input: InputStream): Candidate {
        val files = mutableListOf<File>()
        val trackingFactory = BodyFactory { encoding, type, stream ->
            bodyFactory.createBody(encoding, type, stream).also { body ->
                if (body is BinaryTempFileBody) {
                    files.add(body.file)
                    unclaimed.add(body.file)
                }
            }
        }
        return Candidate(decode(input, trackingFactory), files)
    }

    fun adopt(candidate: Candidate) {
        candidate.files.forEach { unclaimed.remove(it) }
    }

    fun finishResponse() {
        deferred.forEach { it.delete() }
        deferred.clear()
    }

    private fun isBody(list: ImapList, at: Int): Boolean =
        ImapResponseParser.equalsIgnoreCase(list[at], "BODY") && list.getOrNull(at + 1) is ImapList

    // A pending value can only follow BODY + section [+ origin]. Never scan
    // the growing response for every new atom or quoted token.
    private fun pendingBody(list: ImapList): Int {
        val at = list.size - if (list.lastOrNull() is Origin) 3 else 2
        return if (at >= 0 && isBody(list, at)) at else -1
    }

    private fun route(list: ImapList, body: Int, uid: String?): Int {
        val fields = list[body + 1] as ImapList
        val matches = if (section.isEmpty()) fields.isEmpty()
            else fields.size == 1 && section.equals(fields[0] as? String, ignoreCase = true)
        val origin = list.getOrNull(body + 2) as? Origin
        val facts = (if (matches) 1 else 0) or (if (origin != null) 2 else 0) or
            (if (origin == Origin.ZERO) 4 else 0) or (if (allowPartial) 8 else 0)
        return ImapFetchExchange.literal(facts, if (uid == null) 0 else if (uid in uids) 1 else 2)
    }

    private fun bodyValueIndex(list: ImapList, body: Int): Int =
        if (list.getOrNull(body + 2) is Origin) body + 3 else body + 2

    override fun close() {
        finishResponse()
        unclaimed.forEach { it.delete() }
        unclaimed.clear()
    }
}

typealias FolderListItem = app.smallthings.email.legacy.backend.api.FolderInfo

interface IdleRefreshManager {
    fun startTimer(timeout: Long, callback: () -> Unit): IdleRefreshTimer
    fun resetTimers()
}

interface IdleRefreshTimer {
    val isWaiting: Boolean
    fun cancel()
}

interface IdleRefreshTimeoutProvider {
    val idleRefreshTimeoutMs: Long
}

data class ImapClientInfo(
    val appName: String,
    val appVersion: String,
)

internal interface ImapConnection {
    val logId: String
    val connectionGeneration: Int
    val isConnected: Boolean
    val outputStream: OutputStream
    val isUidPlusCapable: Boolean
    val isUtf8AcceptCapable: Boolean
    val isIdleCapable: Boolean

    @Throws(IOException::class, MessagingException::class)
    fun open()

    fun close()

    fun canSendUTF8QuotedStrings(): Boolean

    @Throws(IOException::class, MessagingException::class)
    fun hasCapability(capability: String): Boolean

    @Throws(IOException::class, MessagingException::class)
    fun executeSimpleCommand(command: String): List<ImapResponse>

    @Throws(IOException::class, MessagingException::class)
    fun executeCommandWithIdSet(commandPrefix: String, commandSuffix: String, ids: Set<Long>): List<ImapResponse>

    @Throws(MessagingException::class, IOException::class)
    fun sendCommand(command: String, sensitive: Boolean): String

    @Throws(IOException::class)
    fun sendContinuation(continuation: String)

    @Throws(IOException::class)
    fun readResponse(): ImapResponse

    @Throws(IOException::class)
    fun readResponse(callback: ImapResponseCallback?): ImapResponse

    @Throws(SocketException::class)
    fun setSocketDefaultReadTimeout()

    @Throws(SocketException::class)
    fun setSocketReadTimeout(timeout: Int)
}

internal interface ImapConnectionManager {
    @Throws(MessagingException::class)
    fun getConnection(): ImapConnection

    fun releaseConnection(connection: ImapConnection?)
}

internal interface ImapConnectionProvider {
    fun getConnection(folder: ImapFolder): ImapConnection?
}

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

/**
 * Fetches the list of folders from an IMAP server.
 */
class ImapFolderFetcher internal constructor(
    private val trustedSocketFactory: TrustedSocketFactory,
    private val oAuth2TokenProviderFactory: OAuth2TokenProviderFactory?,
    private val clientInfoAppName: String,
    private val clientInfoAppVersion: String,
    private val imapStoreFactory: ImapStoreFactory,
) : FolderFetcher {
    constructor(
        trustedSocketFactory: TrustedSocketFactory,
        oAuth2TokenProviderFactory: OAuth2TokenProviderFactory?,
        clientInfoAppName: String,
        clientInfoAppVersion: String,
    ) : this(
        trustedSocketFactory,
        oAuth2TokenProviderFactory,
        clientInfoAppName,
        clientInfoAppVersion,
        imapStoreFactory = ImapStore.Companion,
    )

    @Suppress("TooGenericExceptionCaught")
    override fun getFolders(serverSettings: ServerSettings, authStateStorage: AuthStateStorage?): List<RemoteFolder> {
        require(serverSettings.type == "imap")

        val config = object : ImapStoreConfig {
            override val logLabel = "folder-fetcher"
            override fun isSubscribedFoldersOnly() = false
            override fun isExpungeImmediately() = false
            override fun clientInfo() = ImapClientInfo(appName = clientInfoAppName, appVersion = clientInfoAppVersion)
        }
        val oAuth2TokenProvider = createOAuth2TokenProviderOrNull(authStateStorage)
        val store = imapStoreFactory.create(serverSettings, config, trustedSocketFactory, oAuth2TokenProvider)

        return try {
            store.getFolders()
                .asSequence()
                .map { folder ->
                    RemoteFolder(
                        serverId = FolderServerId(folder.serverId),
                        displayName = folder.name,
                        type = folder.type,
                    )
                }
                .toList()
        } catch (e: AuthenticationFailedException) {
            throw FolderFetcherException(messageFromServer = e.messageFromServer, cause = e)
        } catch (e: NegativeImapResponseException) {
            throw FolderFetcherException(messageFromServer = e.responseText, cause = e)
        } catch (e: Exception) {
            throw FolderFetcherException(cause = e)
        } finally {
            store.closeAllConnections()
        }
    }

    private fun createOAuth2TokenProviderOrNull(authStateStorage: AuthStateStorage?): OAuth2TokenProvider? {
        return authStateStorage?.let {
            oAuth2TokenProviderFactory?.create(it)
        }
    }
}

class ImapMessage(uid: String) : MimeMessage() {
    init {
        this.mUid = uid
    }

    fun setSize(size: Int) {
        this.mSize = size
    }
}

class ImapResponseParserException @JvmOverloads constructor(
    override val message: String? = null,
    override val cause: Throwable? = null,
) : RuntimeException(message, cause)

interface ImapStoreConfig {
    val logLabel: String
    fun isSubscribedFoldersOnly(): Boolean
    fun isExpungeImmediately(): Boolean
    fun clientInfo(): ImapClientInfo
    fun defaultClientIdPresetKey(): String? = null
    fun clientInfoProvider(): (() -> ImapClientInfo?)? = null
}
