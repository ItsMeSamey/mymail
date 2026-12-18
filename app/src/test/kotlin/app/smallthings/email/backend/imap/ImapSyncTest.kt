package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.compat.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsAtLeast
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isEmpty
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncConfig.ExpungePolicy
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.store.imap.FetchListener
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.testing.message.buildMessage
import java.util.Date
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.common.mail.Flag
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.legacy.logging.Log
import org.apache.james.mime4j.dom.field.DateTimeField
import org.apache.james.mime4j.field.DefaultFieldParser
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever

private const val ACCOUNT_NAME = "Account-1"
private const val FOLDER_SERVER_ID = "FOLDER_ONE"
private const val MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE = 1000
private const val DEFAULT_VISIBLE_LIMIT = 25
private const val DEFAULT_MESSAGE_DATE = "Tue, 04 Jan 2022 10:00:00 +0100"

class ImapSyncTest {
    private val backendStorage = createBackendStorage()
    private val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
    private val imapStore = TestImapStore()
    private val imapFolder = imapStore.addFolder(FOLDER_SERVER_ID)
    private val imapSync = ImapSync(ACCOUNT_NAME, backendStorage, imapStore)
    private val syncListener = mock<SyncListener>()
    private val defaultSyncConfig = createSyncConfig()

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

    @Test
    fun `sync of empty folder should notify listener`() = runTest {
        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        verify(syncListener).syncStarted(FOLDER_SERVER_ID)
        verify(syncListener).syncAuthenticationSuccess()
        verify(syncListener).syncFinished(FOLDER_SERVER_ID)
        verify(syncListener, never()).syncFailed(folderServerId = any(), message = any(), exception = any())
    }

    @Test
    fun `sync of folder with negative messageCount should return an error`() = runTest {
        imapFolder.messageCount = -1

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        verify(syncListener).syncFailed(
            folderServerId = eq(FOLDER_SERVER_ID),
            message = eq("Exception: Message count -1 for folder $FOLDER_SERVER_ID"),
            exception = any(),
        )
    }

    @Test
    fun `successful sync should close folder`() = runTest {
        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(imapFolder.isClosed).isTrue()
    }

    @Test
    fun `rejected snapshot cannot advance a mailbox epoch`() = runTest {
        backendFolder.setFolderExtraNumber("imapUidValidity", 1L)
        backendFolder.setFolderExtraNumber("imapHighestKnownUid", 54L)
        imapFolder.setUidValidity(2L)
        imapFolder.messageCount = -1

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getFolderExtraNumber("imapUidValidity")).isEqualTo(1L)
        assertThat(backendFolder.getFolderExtraNumber("imapHighestKnownUid")).isEqualTo(54L)
        assertThat(imapFolder.isClosed).isTrue()
        verify(syncListener).syncFailed(eq(FOLDER_SERVER_ID), any(), any())
    }

    @Test
    fun `sync with error should close folder`() = runTest {
        imapFolder.messageCount = -1

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(imapFolder.isClosed).isTrue()
    }

    @Test
    fun `sync with ExpungePolicy ON_POLL should expunge remote folder`() = runTest {
        val syncConfig = defaultSyncConfig.copy(expungePolicy = ExpungePolicy.ON_POLL)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(imapFolder.wasExpunged).isTrue()
    }

    @Test
    fun `sync with ExpungePolicy MANUALLY should not expunge remote folder`() = runTest {
        val syncConfig = defaultSyncConfig.copy(expungePolicy = ExpungePolicy.MANUALLY)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(imapFolder.wasExpunged).isFalse()
    }

    @Test
    fun `sync with ExpungePolicy IMMEDIATELY should not expunge remote folder`() = runTest {
        val syncConfig = defaultSyncConfig.copy(expungePolicy = ExpungePolicy.IMMEDIATELY)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(imapFolder.wasExpunged).isFalse()
    }

    @Test
    fun `all dates sync reads only local IDs to reconcile remote deletions`() = runTest {
        addMessageToBackendFolder(uid = 23)
        addMessageToImapAndBackendFolder(uid = 42, date = DEFAULT_MESSAGE_DATE)
        val folder = spy(backendFolder)
        val storage = mock<BackendStorage>()
        whenever(storage.getFolder(FOLDER_SERVER_ID)).thenReturn(folder)

        ImapSync(ACCOUNT_NAME, storage, imapStore).sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        verify(folder).getMessageServerIds()
        verify(folder, never()).getAllMessagesAndEffectiveDates()
        verify(syncListener).syncRemovedMessage(FOLDER_SERVER_ID, "23")
        verify(syncListener).syncFinished(FOLDER_SERVER_ID)
        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("42")
    }

    @Test
    fun `sync with syncRemoteDeletions=true should remove local messages`() = runTest {
        addMessageToBackendFolder(uid = 42)
        val syncConfig = defaultSyncConfig.copy(syncRemoteDeletions = true)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).isEmpty()
        verify(syncListener).syncStarted(FOLDER_SERVER_ID)
        verify(syncListener).syncFinished(FOLDER_SERVER_ID)
    }

    @Test
    fun `sync with syncRemoteDeletions=false should not remove local messages`() = runTest {
        addMessageToBackendFolder(uid = 23)
        val syncConfig = defaultSyncConfig.copy(syncRemoteDeletions = false)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("23")
        verify(syncListener).syncStarted(FOLDER_SERVER_ID)
        verify(syncListener).syncFinished(FOLDER_SERVER_ID)
    }

    @Test
    fun `sync should remove messages older than earliestPollDate`() = runTest {
        addMessageToImapAndBackendFolder(uid = 23, date = "Mon, 03 Jan 2022 10:00:00 +0100")
        addMessageToImapAndBackendFolder(uid = 42, date = "Wed, 05 Jan 2022 20:00:00 +0100")
        val syncConfig = defaultSyncConfig.copy(
            syncRemoteDeletions = true,
            earliestPollDate = "Tue, 04 Jan 2022 12:00:00 +0100".toDate(),
        )

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("42")
    }

    @Test
    fun `sync with no date window retains cached mail dated before the epoch`() = runTest {
        addMessageToImapAndBackendFolder(uid = 23, date = "Wed, 31 Dec 1969 10:00:00 +0000")
        addMessageToImapAndBackendFolder(uid = 42, date = DEFAULT_MESSAGE_DATE)

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig.copy(earliestPollDate = null), syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("23", "42")
        verify(syncListener, never()).syncRemovedMessage(FOLDER_SERVER_ID, "23")
    }

    @Test
    fun `sync with new messages on server should download messages`() = runTest {
        addMessageToImapFolder(uid = 9)
        addMessageToImapFolder(uid = 13)

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("9", "13")
        verify(syncListener).syncNewMessage(FOLDER_SERVER_ID, messageServerId = "9", isOldMessage = false)
        verify(syncListener).syncNewMessage(FOLDER_SERVER_ID, messageServerId = "13", isOldMessage = false)
    }

    @Test
    fun `sync downloading old messages should notify listener with isOldMessage=true`() = runTest {
        addMessageToBackendFolder(uid = 42)
        addMessageToImapFolder(uid = 23)
        addMessageToImapFolder(uid = 42)

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("23", "42")
        verify(syncListener).syncNewMessage(FOLDER_SERVER_ID, messageServerId = "23", isOldMessage = true)
    }

    @Test
    fun `determining the highest UID should use numerical ordering`() = runTest {
        addMessageToBackendFolder(uid = 9)
        addMessageToBackendFolder(uid = 100)
        // When text ordering is used: "9" > "100" -> highest UID = 9 (when it should be 100)
        // With 80 > 9 the message on the server is considered a new message, but it shouldn't be (80 < 100)
        addMessageToImapFolder(uid = 80)

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        verify(syncListener).syncNewMessage(FOLDER_SERVER_ID, messageServerId = "80", isOldMessage = true)
    }

    @Test
    fun `sync should update flags of existing messages`() = runTest {
        addMessageToBackendFolder(uid = 2)
        addMessageToImapFolder(uid = 2, flags = setOf(Flag.SEEN, Flag.ANSWERED))

        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getMessageFlags(messageServerId = "2")).containsAtLeast(Flag.SEEN, Flag.ANSWERED)
    }

    @Test
    fun `message removed locally during remote flag fetch is skipped`() = runTest {
        addMessageToBackendFolder(uid = 2)
        val remote = object : TestImapFolder(FOLDER_SERVER_ID) {
            override suspend fun fetch(
                messages: List<ImapMessage>,
                fetchProfile: FetchProfile,
                listener: FetchListener?,
                maxDownloadSize: Int,
            ) {
                super.fetch(messages, fetchProfile, listener, maxDownloadSize)
                if (messages.isNotEmpty() && FetchProfile.Item.FLAGS in fetchProfile) {
                    backendFolder.destroyMessages(listOf("2"))
                }
            }
        }
        remote.addMessage(2)
        val store = TestImapStore().apply { addFolder(remote) }

        ImapSync(ACCOUNT_NAME, backendStorage, store).sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).isEmpty()
        verify(syncListener).syncFinished(FOLDER_SERVER_ID)
        verify(syncListener, never()).syncFlagChanged(any(), any())
    }

    @Test
    fun `missing UIDVALIDITY preserves cached messages and generation for retry`() = runTest {
        imapFolder.setUidValidity(15)
        addMessageToImapFolder(uid = 300)
        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)
        val expectedMetadata = backendFolder.extraNumbers.toMap()

        imapFolder.removeAllMessages()
        addMessageToImapFolder(uid = 1)
        imapFolder.setUidValidity(null)
        imapSync.sync(FOLDER_SERVER_ID, defaultSyncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("300")
        assertThat(backendFolder.extraNumbers).isEqualTo(expectedMetadata)
        verify(syncListener).syncFailed(folderServerId = eq(FOLDER_SERVER_ID), message = any(), exception = any())
        verify(syncListener, never()).syncNewMessage(eq(FOLDER_SERVER_ID), eq("1"), any())
        assertThat(imapFolder.isClosed).isTrue()
    }

    @Test
    fun `sync with UIDVALIDITY change should clear all messages`() = runTest {
        imapFolder.setUidValidity(1)
        addMessageToImapFolder(uid = 300)
        addMessageToImapFolder(uid = 301)
        val syncConfig = defaultSyncConfig.copy(syncRemoteDeletions = false)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("300", "301")

        imapFolder.setUidValidity(9000)
        imapFolder.removeAllMessages()
        addMessageToImapFolder(uid = 1)

        imapSync.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("1")
        verify(syncListener).syncNewMessage(FOLDER_SERVER_ID, messageServerId = "1", isOldMessage = false)
    }

    @Test
    fun `sync with multiple FETCH responses when downloading small message should report correct progress`() = runTest {
        val folderServerId = "FOLDER_TWO"
        backendStorage.createBackendFolder(folderServerId)
        val specialImapFolder = object : TestImapFolder(folderServerId) {
            override suspend fun fetch(
                messages: List<ImapMessage>,
                fetchProfile: FetchProfile,
                listener: FetchListener?,
                maxDownloadSize: Int,
            ) {
                super.fetch(messages, fetchProfile, listener, maxDownloadSize)

                // When fetching the body simulate an additional FETCH response
                if (FetchProfile.Item.BODY in fetchProfile) {
                    val message = messages.first()
                    listener?.onFetchResponse(message, isFirstResponse = false)
                }
            }
        }
        specialImapFolder.addMessage(42)
        imapStore.addFolder(specialImapFolder)

        imapSync.sync(folderServerId, defaultSyncConfig, syncListener)

        verify(syncListener, atLeast(1)).syncProgress(folderServerId, completed = 1, total = 1)
        verify(syncListener, never()).syncProgress(folderServerId, completed = 2, total = 1)
    }

    @Test
    fun `partial envelope response keeps server response order and progress`() = runTest {
        val folderId = "PARTIAL"
        backendStorage.createBackendFolder(folderId)
        val envelopes = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        val remote = object : TestImapFolder(folderId) {
            override fun getMessages(
                start: Int, end: Int, earliestDate: Date?, listener: MessageRetrievalListener<ImapMessage>?,
            ): List<ImapMessage> = super.getMessages(start, end, earliestDate, listener).reversed()

            override suspend fun fetch(
                messages: List<ImapMessage>, fetchProfile: FetchProfile, listener: FetchListener?, maxDownloadSize: Int,
            ) {
                if (FetchProfile.Item.ENVELOPE in fetchProfile) {
                    envelopes.addAll(messages.map { it.uid })
                    val returned = messages.filter { it.uid != "22" }.reversed()
                    super.fetch(returned, fetchProfile, listener, maxDownloadSize)
                } else {
                    if (FetchProfile.Item.BODY in fetchProfile) bodies.addAll(messages.map { it.uid })
                    super.fetch(messages, fetchProfile, listener, maxDownloadSize)
                }
            }
        }
        for (uid in 21L..23L) remote.addMessage(uid)
        imapStore.addFolder(remote)

        imapSync.sync(folderId, defaultSyncConfig, syncListener)

        assertThat(envelopes).isEqualTo(listOf("23", "22", "21"))
        assertThat(bodies).isEqualTo(listOf("21", "23"))
        assertThat(backendStorage.getFolder(folderId).getMessageServerIds()).isEqualTo(setOf("21", "23"))
        verify(syncListener, atLeast(1)).syncProgress(folderId, 2, 3)
        verify(syncListener, never()).syncProgress(folderId, 3, 3)
        verify(syncListener).syncFinished(folderId)
    }

    private suspend fun addMessageToBackendFolder(uid: Long, date: String = DEFAULT_MESSAGE_DATE) {
        val messageServerId = uid.toString()
        val message = createSimpleMessage(messageServerId, date).apply {
            setUid(messageServerId)
        }
        backendFolder.saveMessage(message, MessageDownloadState.FULL)

        val highestKnownUid = backendFolder.getFolderExtraNumber("imapHighestKnownUid") ?: 0
        if (uid > highestKnownUid) {
            backendFolder.setFolderExtraNumber("imapHighestKnownUid", uid)
        }
    }

    private fun addMessageToImapFolder(uid: Long, flags: Set<Flag> = emptySet(), date: String = DEFAULT_MESSAGE_DATE) {
        imapFolder.addMessage(uid, flags, date)
    }

    private fun TestImapFolder.addMessage(
        uid: Long,
        flags: Set<Flag> = emptySet(),
        date: String = DEFAULT_MESSAGE_DATE,
    ) {
        val messageServerId = uid.toString()
        val message = createSimpleMessage(messageServerId, date)
        addMessage(uid, message)

        if (flags.isNotEmpty()) {
            val imapMessage = getMessage(messageServerId)
            setFlags(listOf(imapMessage), flags, true)
        }
    }

    private suspend fun addMessageToImapAndBackendFolder(uid: Long, date: String) {
        addMessageToBackendFolder(uid, date)
        addMessageToImapFolder(uid, date = date)
    }

    @Test
    fun searchKeepsTheSameGenerationAndOnlyPublishesTheCompletePrefix() = runTest {
        val remote = TestImapStore()
        var calls = 0
        val folder = object : TestImapFolder(FOLDER_SERVER_ID) {
            override suspend fun fetch(
                messages: List<ImapMessage>, fetchProfile: FetchProfile, listener: FetchListener?, maxDownloadSize: Int,
            ) {
                calls++
                for (row in messages.asReversed()) {
                    if (calls == 2 && row.uid == "8") continue
                    listener?.onFetchResponse(row, true)
                    listener?.onFetchResponse(row, false)
                }
            }
        }
        remote.addFolder(folder)
        val command = CommandDownloadMessage(backendStorage, remote)
        val page = app.smallthings.email.legacy.backend.api.SearchPage(
            ACCOUNT_NAME, 5L, FOLDER_SERVER_ID, 1L, listOf("10", "9", "8", "7"),
        ) { true }
        val first = page.subList(0, 2)
        assertThat(first.epoch).isEqualTo(1L)
        assertThat(first.serverId).isEqualTo(FOLDER_SERVER_ID)
        val cached = ImapMessage("10").apply { setFlag(Flag.FLAGGED, true) }
        backendFolder.saveMessage(cached, MessageDownloadState.FULL)
        val failure = runCatching { command.downloadSearchPage(page) }.exceptionOrNull()
        assertThat(failure is app.smallthings.email.core.common.exception.MessagingException).isTrue()
        assertThat(backendFolder.getMessageServerIds()).containsExactlyInAnyOrder("10", "9")
        assertThat(backendFolder.getMessageFlags("10")).containsExactlyInAnyOrder(Flag.FLAGGED, Flag.X_DOWNLOADED_FULL)
        assertThat(folder.isClosed).isTrue()
        assertThat(calls).isEqualTo(2)

        folder.setUidValidity(2L)
        val stale = runCatching { command.downloadSearchPage(first) }.exceptionOrNull()
        assertThat(stale is app.smallthings.email.core.common.exception.MessagingException).isTrue()
        assertThat(calls).isEqualTo(2)
        assertThat(folder.isClosed).isTrue()
    }

    @Test
    fun explicitDownloadWithNoMatchingFetchKeepsTheExistingPartialMessage() = runTest {
        val cache = ImapMessage("17").apply { setFlag(Flag.FLAGGED, true) }
        backendFolder.saveMessage(cache, MessageDownloadState.PARTIAL)
        val remote = TestImapStore()
        val folder = object : TestImapFolder(FOLDER_SERVER_ID) {
            override suspend fun fetch(
                messages: List<ImapMessage>, fetchProfile: FetchProfile, listener: FetchListener?, maxDownloadSize: Int,
            ) {
                // The server completed UID FETCH but the requested UID had already disappeared.
            }
        }
        remote.addFolder(folder)
        val command = CommandDownloadMessage(backendStorage, remote)
        val failure = runCatching { command.downloadCompleteMessage(FOLDER_SERVER_ID, "17") }.exceptionOrNull()
        assertThat(failure is app.smallthings.email.core.common.exception.MessagingException).isTrue()
        assertThat(backendFolder.getMessageFlags("17")).containsExactlyInAnyOrder(Flag.FLAGGED, Flag.X_DOWNLOADED_PARTIAL)
        assertThat(folder.isClosed).isTrue()
    }

    @Test
    fun guardedFetchDisposesUnpublishedLeavesAndPreservesTransferredFile() = runTest {
        val directory = java.nio.file.Files.createTempDirectory("guarded-download").toFile()
        val previous = BinaryTempFileBody.getTempDirectory()
        BinaryTempFileBody.setTempDirectory(directory)
        try {
            val remote = TestImapStore()
            lateinit var fetchedFile: java.io.File
            val folder = object : TestImapFolder(FOLDER_SERVER_ID) {
                override suspend fun fetch(
                    messages: List<ImapMessage>, fetchProfile: FetchProfile, listener: FetchListener?, maxDownloadSize: Int,
                ) {
                    val message = messages.single()
                    val body = BinaryTempFileBody("8bit")
                    body.outputStream.use { it.write(17) }
                    fetchedFile = body.file
                    val parts = MimeMultipart("multipart/mixed", "boundary")
                    parts.addBodyPart(MimeBodyPart.create(body, "application/octet-stream"))
                    message.body = parts
                    listener?.onFetchResponse(message, true)
                }
            }
            remote.addFolder(folder)
            val command = CommandDownloadMessage(backendStorage, remote)
            command.downloadCompleteMessage(FOLDER_SERVER_ID, "17", 1L) { /* stale local target */ }
            assertThat(fetchedFile.exists()).isFalse()
            val failure = runCatching {
                command.downloadCompleteMessage(FOLDER_SERVER_ID, "17", 1L) { error("synthetic publication failure") }
            }.exceptionOrNull()
            assertThat(failure?.message).isEqualTo("synthetic publication failure")
            assertThat(fetchedFile.exists()).isFalse()
            val stored = java.io.File(directory, "stored")
            command.downloadCompleteMessage(FOLDER_SERVER_ID, "17", 1L) {
                java.nio.file.Files.move(fetchedFile.toPath(), stored.toPath())
            }
            assertThat(stored.readBytes().toList()).isEqualTo(listOf(17.toByte()))
            assertThat(folder.isClosed).isTrue()
        } finally {
            BinaryTempFileBody.setTempDirectory(previous)
            directory.deleteRecursively()
        }
    }

    @Test
    fun boundDownloadRejectsReusedUidAfterMailboxEpochChanges() = runTest {
        val remote = TestImapStore()
        val folder = object : TestImapFolder(FOLDER_SERVER_ID) {
            override fun getUidValidity(): Long = 2L
            override suspend fun fetch(
                messages: List<ImapMessage>, fetchProfile: FetchProfile, listener: FetchListener?, maxDownloadSize: Int,
            ) = error("A changed mailbox reached FETCH")
        }
        remote.addFolder(folder)
        val failure = runCatching {
            CommandDownloadMessage(backendStorage, remote).downloadCompleteMessage(FOLDER_SERVER_ID, "17", 1L)
        }.exceptionOrNull()
        assertThat(failure is app.smallthings.email.core.common.exception.MessagingException).isTrue()
        assertThat(folder.isClosed).isTrue()
    }

    @Test
    fun explicitDownloadWithMatchingBodySavesFullMessage() = runTest {
        addMessageToImapFolder(17L, setOf(Flag.FLAGGED))
        CommandDownloadMessage(backendStorage, imapStore).downloadCompleteMessage(FOLDER_SERVER_ID, "17")
        assertThat(backendFolder.getMessageFlags("17")).containsExactlyInAnyOrder(Flag.FLAGGED, Flag.X_DOWNLOADED_FULL)
    }

    private fun createBackendStorage(): InMemoryBackendStorage {
        return InMemoryBackendStorage().apply {
            createBackendFolder(FOLDER_SERVER_ID)
        }
    }

    private fun InMemoryBackendStorage.createBackendFolder(serverId: String) {
        createFolderUpdater().use { updater ->
            val folderInfo = FolderInfo(
                serverId = serverId,
                name = "irrelevant",
                type = FolderType.REGULAR,
            )
            updater.createFolders(listOf(folderInfo))
        }
    }

    private fun createSyncConfig(): SyncConfig {
        return SyncConfig(
            expungePolicy = ExpungePolicy.MANUALLY,
            earliestPollDate = null,
            syncRemoteDeletions = true,
            maximumAutoDownloadMessageSize = MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE,
            defaultVisibleLimit = DEFAULT_VISIBLE_LIMIT,
            syncFlags = setOf(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED),
        )
    }

    private fun createSimpleMessage(uid: String, date: String, text: String = "UID: $uid"): Message {
        return buildMessage {
            header(name = "Subject", value = "Test Message")
            header(name = "From", value = "alice@domain.example")
            header(name = "To", value = "Bob <bob@domain.example>")
            header(name = "Date", value = date)
            header(name = "Message-ID", value = "<msg-$uid@domain.example>")

            textBody(text)
        }
    }
}

private fun String.toDate(): Date {
    val dateTimeField = DefaultFieldParser.parse("Date: $this") as DateTimeField
    return dateTimeField.date
}
