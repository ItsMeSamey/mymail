package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import app.smallthings.email.legacy.mail.power.WakeLock
import app.smallthings.email.legacy.mail.store.imap.ImapResponseHelper.createImapResponseList
import app.smallthings.email.legacy.mail.testing.security.FakeTrustManager
import app.smallthings.email.legacy.mail.testing.security.SimpleTrustedSocketFactory
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import assertk.fail
import java.io.OutputStream
import java.util.Date
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

fun createImapMessage(uid: String) = ImapMessage(uid)

class CopyUidReceiptContractTest {
    private val requested = setOf("4", "7", "8")

    private fun parse(vararg lines: String) =
        UidCopyResponse.parse(createImapResponseList(*lines), allowUntaggedResponse = true, expectedSourceUids = requested)

    @Test fun splitAndDescendingRangesRetainOrdinalIdentity() {
        val expected = ImapMoveReceipt(22L, mapOf("4" to "101", "7" to "102", "8" to "103"))
        assertEquals(expected, parse("* OK [COPYUID 22 4,7:8 101:103]", "A OK done"))
        assertEquals(expected, parse("A OK [COPYUID 22 4 101]", "* OK [COPYUID 22 8:7 103:102]", "B OK done"))
        assertEquals(expected, parse("* OK [COPYUID 22 4,7:8 101:103]", "A OK [COPYUID 22 4,7:8 101:103]"))
        assertEquals(ImapMoveReceipt(22, mapOf("7" to "102")), parse("A OK [COPYUID 22 7 102]"))
    }

    @Test fun successfulOmissionAndConflictingEvidenceRemainDistinct() {
        assertNull(parse("A OK accepted"))
        val unusable = ImapMoveReceipt.unusable
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101]", "B OK [COPYUID 22 4 102]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101]", "B OK [COPYUID 23 7 102]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4,7 101,101]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4,bad 101]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101,garbage]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4:4294967295 1:4294967292]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 0]"))
    }
}

class FakeImapStore : ImapStore {
    private var openConnectionCount = 0

    var getFoldersAction: () -> List<FolderListItem> = { fail("getFoldersAction not set") }
    val hasOpenConnections: Boolean
        get() = openConnectionCount != 0

    override val combinedPrefix: String?
        get() = null

    override fun checkSettings() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getFolder(name: String): ImapFolder {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getFolders(): List<FolderListItem> {
        openConnectionCount++
        return getFoldersAction()
    }

    override fun closeAllConnections() {
        openConnectionCount = 0
    }

    override fun fetchImapPrefix() {
        throw UnsupportedOperationException("not implemented")
    }
}

class FakeImapStoreConfig : ImapStoreConfig {
    var expungeImmediately = true

    override var logLabel: String = "irrelevant"

    override fun isSubscribedFoldersOnly(): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override fun isExpungeImmediately(): Boolean = expungeImmediately

    override fun clientInfo(): ImapClientInfo {
        throw UnsupportedOperationException("not implemented")
    }
}

internal object ImapCommandSplitter {
    fun splitCommand(prefix: String, suffix: String, groupedIds: GroupedIds, lengthLimit: Int): List<String> {
        val commands = mutableListOf<String>()
        val ending = if (suffix.isEmpty()) "" else " $suffix"
        val fixedBytes = prefix.toByteArray().size + 1L + ending.toByteArray().size
        val tokens = groupedIds.ids.sorted().asSequence().map { it.toString() } +
            groupedIds.idGroups.asSequence().map { it.toString() }
        val ids = StringBuilder()
        for (token in tokens) {
            if (fixedBytes + token.length > lengthLimit) {
                throw MessagingException("IMAP command exceeds the maximum length for a single UID or range")
            }
            if (ids.isNotEmpty() && fixedBytes + ids.length + 1 + token.length > lengthLimit) {
                commands.add("$prefix $ids$ending")
                ids.setLength(0)
            }
            if (ids.isNotEmpty()) ids.append(',')
            ids.append(token)
        }
        if (ids.isNotEmpty()) commands.add("$prefix $ids$ending")
        return commands
    }
}

class ImapFolderFetcherTest {
    private val fakeTrustManager = FakeTrustManager()
    private val trustedSocketFactory = SimpleTrustedSocketFactory(fakeTrustManager)
    private val fakeImapStore = FakeImapStore()
    private val folderFetcher = ImapFolderFetcher(
        trustedSocketFactory = trustedSocketFactory,
        oAuth2TokenProviderFactory = null,
        clientInfoAppName = "irrelevant",
        clientInfoAppVersion = "irrelevant",
        imapStoreFactory = { _, _, _, _ ->
            fakeImapStore
        },
    )
    private val serverSettings = ServerSettings(
        type = "imap",
        host = "irrelevant",
        port = 9999,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.PLAIN,
        username = "irrelevant",
        password = "irrelevant",
        clientCertificateAlias = null,
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = true,
            pathPrefix = null,
            useCompression = false,
            sendClientInfo = false,
        ),
    )

    @Suppress("LongMethod")
    @Test
    fun `regular folder list`() {
        fakeImapStore.getFoldersAction = {
            listOf(
                FolderListItem(
                    serverId = "INBOX",
                    name = "INBOX",
                    type = FolderType.INBOX,
                ),
                FolderListItem(
                    serverId = "[Gmail]/All Mail",
                    name = "[Gmail]/All Mail",
                    type = FolderType.ARCHIVE,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Drafts",
                    name = "[Gmail]/Drafts",
                    type = FolderType.DRAFTS,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Important",
                    name = "[Gmail]/Important",
                    type = FolderType.REGULAR,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Sent Mail",
                    name = "[Gmail]/Sent Mail",
                    type = FolderType.SENT,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Spam",
                    name = "[Gmail]/Spam",
                    type = FolderType.SPAM,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Starred",
                    name = "[Gmail]/Starred",
                    type = FolderType.REGULAR,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Trash",
                    name = "[Gmail]/Trash",
                    type = FolderType.TRASH,
                ),
            )
        }

        val folders = folderFetcher.getFolders(serverSettings, authStateStorage = null)

        assertThat(folders).containsExactly(
            RemoteFolder(
                serverId = FolderServerId("INBOX"),
                displayName = "INBOX",
                type = FolderType.INBOX,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/All Mail"),
                displayName = "[Gmail]/All Mail",
                type = FolderType.ARCHIVE,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Drafts"),
                displayName = "[Gmail]/Drafts",
                type = FolderType.DRAFTS,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Important"),
                displayName = "[Gmail]/Important",
                type = FolderType.REGULAR,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Sent Mail"),
                displayName = "[Gmail]/Sent Mail",
                type = FolderType.SENT,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Spam"),
                displayName = "[Gmail]/Spam",
                type = FolderType.SPAM,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Starred"),
                displayName = "[Gmail]/Starred",
                type = FolderType.REGULAR,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Trash"),
                displayName = "[Gmail]/Trash",
                type = FolderType.TRASH,
            ),
        )
        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `authentication error should throw FolderFetcherException with server message`() {
        fakeImapStore.getFoldersAction = {
            throw AuthenticationFailedException(message = "Authentication failed", messageFromServer = "Server error")
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isEqualTo("Server error")

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `NegativeImapResponseException should throw FolderFetcherException with reply text as messageFromServer`() {
        fakeImapStore.getFoldersAction = {
            throw NegativeImapResponseException(
                message = "irrelevant",
                responses = createImapResponseList("x NO [NOPERM] Access denied"),
            )
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isEqualTo("Access denied")

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `unexpected exception should throw FolderFetcherException`() {
        fakeImapStore.getFoldersAction = {
            error("unexpected")
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isNull()

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }
}

class NegativeImapResponseExceptionTest {
    @Test
    fun `responseText property should contain response text of last response`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList("x NO [AUTHENTICATIONFAILED] Authentication error #23"),
        )

        assertThat(exception.responseText).isEqualTo("Authentication error #23")
    }

    @Test
    fun `responseText property should be null when last response does not contain response text`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList("x NO"),
        )

        assertThat(exception.responseText).isNull()
    }

    @Test
    fun `alertText property should contain alert text of last response`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList("x NO [ALERT] Service is shutting down"),
        )

        assertThat(exception.alertText).isEqualTo("Service is shutting down")
    }

    @Test
    fun `alertText property should be null when last response does not contain alert text`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList("x NO Not allowed"),
        )

        assertThat(exception.alertText).isNull()
    }

    @Test
    fun `wasByeResponseReceived() should return true when BYE response was received`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList(
                "* EXISTS 1",
                "* BYE",
                "x OK",
            ),
        )

        assertThat(exception.wasByeResponseReceived()).isTrue()
    }

    @Test
    fun `wasByeResponseReceived() should return false when no BYE response was received`() {
        val exception = NegativeImapResponseException(
            message = "Test",
            responses = createImapResponseList(
                "* EXISTS 1",
                "x OK",
            ),
        )

        assertThat(exception.wasByeResponseReceived()).isFalse()
    }
}

@Suppress("LongParameterList")
internal class SimpleImapSettings(
    override val host: String,
    override val port: Int = 0,
    override val connectionSecurity: ConnectionSecurity = ConnectionSecurity.NONE,
    override val authType: AuthType,
    override val username: String,
    override val password: String? = null,
    override val useCompression: Boolean = false,
    override val clientInfo: ImapClientInfo? = null,
) : ImapSettings {
    override val clientCertificateAlias: String? = null

    override var pathPrefix: String? = null
    override var pathDelimiter: String? = null

    override fun setCombinedPrefix(prefix: String?) = Unit
}

class TestIdleRefreshManager : IdleRefreshManager {
    private val timers = mutableListOf<TestIdleRefreshTimer>()

    @Synchronized
    override fun startTimer(timeout: Long, callback: () -> Unit): TestIdleRefreshTimer {
        return TestIdleRefreshTimer(timeout, callback).also { timer -> timers.add(timer) }
    }

    @Synchronized
    override fun resetTimers() {
        for (timer in timers) {
            timer.trigger()
        }
        timers.clear()
    }

    fun getTimeoutValue(): Long? = timers.map { it.timeout }.minOrNull()
}

class TestIdleRefreshTimer(val timeout: Long, private val callback: () -> Unit) : IdleRefreshTimer {
    override var isWaiting: Boolean = true
        private set

    @Synchronized
    override fun cancel() {
        isWaiting = false
    }

    fun trigger() {
        isWaiting = false
        callback()
    }
}

internal open class TestImapConnection(val timeout: Long, override val connectionGeneration: Int = 1) : ImapConnection {
    override val logId: String = "testConnection"
    override var isConnected: Boolean = false
        protected set
    override val outputStream: OutputStream
        get() = TODO("Not yet implemented")
    override val isUidPlusCapable: Boolean = true
    override val isUtf8AcceptCapable: Boolean = false
    override var isIdleCapable: Boolean = true
        protected set

    val defaultSocketReadTimeout = 30 * 1000
    var currentSocketReadTimeout = defaultSocketReadTimeout
        protected set

    @Volatile
    private var tag: Int = 0

    private val receivedCommands = LinkedBlockingDeque<String>()
    private val responses = LinkedBlockingDeque<Response>()

    private val readResponseLock = ReentrantLock()
    private val readResponseLockCondition = readResponseLock.newCondition()

    override fun open() {
        isConnected = true
    }

    override fun close() {
        isConnected = false
    }

    override fun canSendUTF8QuotedStrings(): Boolean {
        return false // to be mocked where appropriate
    }

    override fun hasCapability(capability: String): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override fun executeSimpleCommand(command: String): List<ImapResponse> {
        throw UnsupportedOperationException("not implemented")
    }

    override fun executeCommandWithIdSet(
        commandPrefix: String,
        commandSuffix: String,
        ids: Set<Long>,
    ): List<ImapResponse> {
        throw UnsupportedOperationException("not implemented")
    }

    override fun sendCommand(command: String, sensitive: Boolean): String {
        val tag = ++tag
        println(">>> $tag $command")

        receivedCommands.add(command)
        return tag.toString()
    }

    override fun sendContinuation(continuation: String) {
        println(">>> $continuation")
        receivedCommands.add(continuation)
    }

    override fun readResponse(): ImapResponse {
        readResponseLock.withLock {
            readResponseLockCondition.signal()
        }
        val imapResponse = when (val response = responses.take()) {
            is Response.Continuation -> ImapResponseHelper.createImapResponse("+ ${response.text}")
            is Response.Tagged -> ImapResponseHelper.createImapResponse("$tag ${response.response}")
            is Response.Untagged -> ImapResponseHelper.createImapResponse("* ${response.response}")
            is Response.Action -> response.action()
        }

        println("<<< $imapResponse")

        return imapResponse
    }

    override fun readResponse(callback: ImapResponseCallback?): ImapResponse {
        throw UnsupportedOperationException("not implemented")
    }

    override fun setSocketDefaultReadTimeout() {
        currentSocketReadTimeout = defaultSocketReadTimeout
    }

    override fun setSocketReadTimeout(timeout: Int) {
        currentSocketReadTimeout = timeout
    }

    fun waitForCommand(command: String) {
        do {
            val receivedCommand = receivedCommands.poll(timeout, TimeUnit.SECONDS) ?: throw AssertionError("Timeout")
        } while (receivedCommand != command)
    }

    fun waitForBlockingRead() {
        readResponseLock.withLock {
            readResponseLockCondition.await(timeout, TimeUnit.SECONDS)
        }
    }

    fun throwOnRead(block: () -> Nothing) {
        responses.add(Response.Action(block))
    }

    fun enqueueTaggedServerResponse(response: String) {
        responses.add(Response.Tagged(response))
    }

    fun enqueueUntaggedServerResponse(response: String) {
        responses.add(Response.Untagged(response))
    }

    fun enqueueContinuationServerResponse(text: String = "") {
        responses.add(Response.Continuation(text))
    }

    fun setIdleNotSupported() {
        isIdleCapable = false
    }
}

private sealed class Response {
    class Tagged(val response: String) : Response()
    class Untagged(val response: String) : Response()
    class Continuation(val text: String) : Response()
    class Action(val action: () -> ImapResponse) : Response()
}

internal open class TestImapFolder(
    override val serverId: String,
    val connection: TestImapConnection,
) : ImapFolder {
    override var mode: OpenMode? = null
        protected set

    override var messageCount: Int = 0
        protected set

    override var isOpen: Boolean = false
        protected set

    private var openAction: () -> Unit = {}

    override fun exists(): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override fun open(mode: OpenMode) {
        openAction()
        this.mode = mode
        connection.open()
        isOpen = true
    }

    override fun close() {
        connection.close()
        isOpen = false
        mode = null
    }

    override fun getUidValidity(): Long? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getMessage(uid: String): ImapMessage {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getUidFromMessageId(messageId: String): String? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getMessages(
        start: Int,
        end: Int,
        earliestDate: Date?,
        listener: MessageRetrievalListener<ImapMessage>?,
    ): List<ImapMessage> {
        throw UnsupportedOperationException("not implemented")
    }

    override fun areMoreMessagesAvailable(indexOfOldestMessage: Int, earliestDate: Date?): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override suspend fun fetch(
        messages: List<ImapMessage>,
        fetchProfile: FetchProfile,
        listener: FetchListener?,
        maxDownloadSize: Int,
    ) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun fetchPart(
        message: ImapMessage,
        part: Part,
        bodyFactory: BodyFactory,
        maxDownloadSize: Int,
    ) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun search(
        queryString: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> {
        throw UnsupportedOperationException("not implemented")
    }

    override fun appendMessages(messages: List<Message>): Map<String, String>? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun setFlagsForAllMessages(flags: Set<Flag>, value: Boolean) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun copyMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun moveMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun deleteMessages(messages: List<ImapMessage>) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun deleteAllMessages() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun expunge() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun expungeUids(uids: List<String>) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun create(folderType: FolderType): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    fun throwOnOpen(block: () -> Nothing) {
        openAction = block
    }
}

internal class TestImapStore(private val folder: ImapFolder) : ImapStore, ImapConnectionProvider {
    override val combinedPrefix: String?
        get() = throw UnsupportedOperationException("Not yet implemented")

    override fun checkSettings() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getFolder(name: String): ImapFolder {
        return folder
    }

    override fun getFolders(): List<FolderListItem> {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getConnection(folder: ImapFolder): ImapConnection {
        if (folder !is TestImapFolder) throw AssertionError("getConnection() called with unknown ImapFolder instance")
        return folder.connection
    }

    override fun closeAllConnections() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun fetchImapPrefix() {
        throw UnsupportedOperationException("not implemented")
    }
}

class TestWakeLock(private val timeoutSeconds: Long, isHeld: Boolean = false) : WakeLock {
    var isHeld = isHeld
        private set

    private val lock = ReentrantLock()
    private val lockCondition = lock.newCondition()

    override fun acquire() {
        lock.withLock {
            if (isHeld) throw AssertionError("Tried to acquire wakelock we're already holding")

            isHeld = true
        }
    }

    override fun release() {
        lock.withLock {
            if (!isHeld) throw AssertionError("Tried to release a wakelock we're not holding")

            isHeld = false
            lockCondition.signal()
        }
    }

    override fun acquire(timeout: Long) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun setReferenceCounted(counted: Boolean) {
        throw UnsupportedOperationException("not implemented")
    }

    fun waitForRelease() {
        lock.withLock {
            if (isHeld) {
                lockCondition.await(timeoutSeconds, TimeUnit.SECONDS)
            }
        }
    }
}

class UidCopyResponseTest {
    @Test
    fun splitFramesKeepFirstOccurrenceOrderAndExactSourceSpelling() {
        val rows = createImapResponseList(
            "* OK [COPYUID +22 7:6 12:11]",
            "A OK [copyuid 022 7,9 12,14]",
        )
        val ordered = UidCopyResponse.parse(rows, true, setOf("6", "7", "9"))
        assertThat(ordered?.uidMapping?.keys?.toList()).isEqualTo(listOf("7", "6", "9"))
        assertThat(UidCopyResponse.parse(rows, true, setOf("06", "7", "9"))).isEqualTo(ImapMoveReceipt.unusable)
        assertThat(UidCopyResponse.parse(rows, true, setOf("6", "+6", "7", "9"))).isEqualTo(ImapMoveReceipt.unusable)
        val contradiction = createImapResponseList("A OK [COPYUID 22 4 17]", "B OK [COPYUID 22 7 17]")
        assertThat(UidCopyResponse.parse(contradiction)).isNull()
        assertThat(UidCopyResponse.parse(contradiction, false, setOf("4", "7"))).isEqualTo(ImapMoveReceipt.unusable)
    }

    @Test
    fun `parse() with COPYUID response should return UID mapping`() {
        val imapResponses = createImapResponseList("x OK [COPYUID 1 1,3:5 7:10] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNotNull()
            .transform { it.uidMapping }
            .isEqualTo(
                mapOf(
                    "1" to "7",
                    "3" to "8",
                    "4" to "9",
                    "5" to "10",
                ),
            )
    }

    @Test
    fun `parse() with allowed untagged COPYUID response should return UID mapping`() {
        val imapResponses = createImapResponseList(
            "* OK [COPYUID 1 1,3 10:11]",
            "* 1 EXPUNGE",
            "* 1 EXPUNGE",
            "x OK MOVE completed",
        )

        val result = UidCopyResponse.parse(imapResponses, allowUntaggedResponse = true)

        assertThat(result).isNotNull()
            .transform { it.uidMapping }
            .isEqualTo(
                mapOf(
                    "1" to "10",
                    "3" to "11",
                ),
            )
    }

    @Test
    fun `parse() with untagged response when not allowed should return null`() {
        val imapResponses = createImapResponseList("* OK [COPYUID 1 1,3:5 7:10] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with response containing too few items should return null`() {
        val imapResponses = createImapResponseList("x OK")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() without OK response should return null`() {
        val imapResponses = createImapResponseList("x BYE Logout")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() without response text list should return null`() {
        val imapResponses = createImapResponseList("x OK Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with response text list containing too few items should return null`() {
        val imapResponses = createImapResponseList("x OK [A B C] Success")
        val result = UidCopyResponse.parse(imapResponses)
        assertThat(result).isNull()
    }

    @Test
    fun `parse() without COPYUID response should return null`() {
        val imapResponses = createImapResponseList("x OK [A B C D] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with first COPYUID argument not being a string should return null`() {
        val imapResponses = createImapResponseList("x OK [COPYUID () C D] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with second COPYUID argument not being a string should return null`() {
        val imapResponses = createImapResponseList("x OK [COPYUID B () D] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with third COPYUID argument not being a string should return null`() {
        val imapResponses = createImapResponseList("x OK [COPYUID B C ()] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with non-number COPYUID arguments should return null`() {
        val imapResponses = createImapResponseList("x OK [COPYUID B C D] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }

    @Test
    fun `parse() with unbalanced COPYUID arguments should return null`() {
        val imapResponses = createImapResponseList("x OK [COPYUID B 1 1,2] Success")

        val result = UidCopyResponse.parse(imapResponses)

        assertThat(result).isNull()
    }
}
