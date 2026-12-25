package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.compat.backend.testing.InMemoryBackendFolder
import app.smallthings.email.compat.backend.testing.InMemoryBackendStorage
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageRetrievalListener
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.store.imap.FetchListener
import app.smallthings.email.legacy.mail.store.imap.FolderListItem
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.legacy.mail.store.imap.createImapMessage
import java.util.Date
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSearchGenerationTest {
    @Test
    fun matchedUidsAndGenerationComeFromOneReadOnlySelection() {
        val providerOrder = listOf("3", "4294967295", "27", "027", "2147483648")
        val folder = object : TestImapFolder("Synthetic") {
            override fun searchStrict(queryString: String, performFullTextSearch: Boolean): List<String> {
                assertEquals(OpenMode.READ_ONLY, mode)
                assertEquals("only in body", queryString)
                assertTrue(performFullTextSearch)
                return providerOrder
            }

            override fun getUidValidity(): Long {
                assertEquals(OpenMode.READ_ONLY, mode)
                return 101L
            }
        }
        val search = CommandSearch(TestImapStore().also { it.addFolder(folder) })
        val result = search.searchWithGeneration("Synthetic", "only in body", true)
        assertEquals(listOf("4294967295", "2147483648", "27", "027", "3"), result.serverIds)
        assertEquals(listOf("3", "4294967295", "27", "027", "2147483648"), providerOrder)
        assertEquals(101L, result.uidValidity)
        assertTrue(folder.isClosed)
    }

    @Test
    fun legacySearchKeepsFlagsAndOrdersWithoutEditingTheProviderList() {
        val providerOrder = listOf("bad", "8", "-1", "4294967296", "08", "0")
        val folder = object : TestImapFolder("Synthetic") {
            override fun search(
                queryString: String?,
                requiredFlags: Set<Flag>?,
                forbiddenFlags: Set<Flag>?,
                performFullTextSearch: Boolean,
            ): List<String> {
                assertEquals(OpenMode.READ_ONLY, mode)
                assertEquals(null, queryString)
                assertEquals(setOf(Flag.SEEN), requiredFlags)
                assertEquals(setOf(Flag.DELETED), forbiddenFlags)
                assertEquals(false, performFullTextSearch)
                return providerOrder
            }
        }
        val search = CommandSearch(TestImapStore().also { it.addFolder(folder) })
        val result = search.search("Synthetic", null, setOf(Flag.SEEN), setOf(Flag.DELETED), false)
        assertEquals(listOf("4294967296", "8", "08", "0", "-1", "bad"), result.serverIds)
        assertEquals(1L, result.uidValidity)
        assertEquals(listOf("bad", "8", "-1", "4294967296", "08", "0"), providerOrder)
        assertTrue(folder.isClosed)
    }
}

class FolderRefreshDiagnosticsTest {
    private val prefix = "旅行&/"
    private val archive = prefix + "Archive"
    private val storage = InMemoryBackendStorage()
    private val logger = TestLogger()

    @Test
    fun refreshLogsCountsWithoutFolderIdentifiersOrDisplayNames() {
        val privateMarker = "folder-owner@example.invalid"
        val added = "add-$privateMarker"
        val displayName = "display-$privateMarker"
        stored("remove-$privateMarker")

        refresh(prefix + added) { displayName }

        assertEquals(setOf(added), storage.folders.keys)
        assertEquals(displayName, storage.getFolder(added).name)
        val diagnostics = logger.events.map { it.message }
        assertTrue(diagnostics.any { "creating 1 folders" in it })
        assertTrue(diagnostics.any { "removing 1 folders" in it })
        assertFalse(diagnostics.any { privateMarker in it })
    }

    @Test
    fun missingSnapshotDoesNotRemoveOfflineFolders() {
        val retained = stored(archive)
        refresh()
        assertSame(retained, storage.getFolder(archive))
        assertEquals("offline:$archive", retained.name)
    }

    @Test
    fun decodedNamespaceKeepsExistingFullIdAndItsOfflineState() {
        val retained = stored(archive)
        stored("Gone")

        repeat(2) { refresh(archive, prefix + "New") }

        assertEquals(setOf(archive, "New"), storage.folders.keys)
        assertSame(retained, storage.getFolder(archive))
        assertEquals("Archive", retained.name)
        assertEquals(42L, retained.extraNumbers["uidValidity"])
    }

    @Test
    fun bothStoredSpellingsArePreservedWithoutMergingOrReclassifying() {
        val full = stored(archive)
        val relative = stored("Archive")

        refresh(archive)

        assertEquals(setOf(archive, "Archive"), storage.folders.keys)
        assertSame(full, storage.getFolder(archive))
        assertSame(relative, storage.getFolder("Archive"))
        assertEquals("offline:$archive", full.name)
        assertEquals("offline:Archive", relative.name)
    }

    @Test
    fun overlappingServerNamesLeaveAmbiguousOfflineRowAloneAndReconcileUnrelatedRows() {
        val retained = stored(archive)
        stored("Gone")

        refresh(archive, prefix + archive, prefix + "New")

        assertSame(retained, storage.getFolder(archive))
        assertEquals("offline:$archive", retained.name)
        assertEquals(setOf(archive, prefix + archive, "New"), storage.folders.keys)
    }

    @Test
    fun freshNestedAndInboxNamesGetDistinctAddressableIdsAndSurviveRefresh() {
        val names = arrayOf("INBOX", archive, prefix + archive, prefix + "INBOX")

        refresh(*names)
        val first = storage.folders.toMap()
        refresh(*names.reversedArray())

        assertEquals(setOf("INBOX", "Archive", prefix + archive, prefix + "INBOX"), storage.folders.keys)
        for ((id, folder) in first) assertSame(folder, storage.getFolder(id))
    }

    @Test
    fun newlyListedNestedNamesDoNotStealOrGetHiddenByExistingIds() {
        val oldFull = stored(archive)
        refresh("INBOX", archive)
        val inbox = storage.getFolder("INBOX")
        oldFull.name = "retained archive"
        inbox.name = "retained inbox"

        val names = arrayOf("INBOX", archive, prefix + "INBOX", prefix + archive)
        refresh(*names.reversedArray())
        val expanded = storage.folders.toMap()
        refresh(*names)

        assertEquals(setOf("INBOX", archive, prefix + "INBOX", prefix + archive), expanded.keys)
        assertEquals(expanded.keys, storage.folders.keys)
        for ((id, folder) in expanded) assertSame(folder, storage.getFolder(id))
        assertSame(inbox, storage.getFolder("INBOX"))
        assertSame(oldFull, storage.getFolder(archive))
        assertEquals("retained inbox", inbox.name)
        assertEquals("retained archive", oldFull.name)
        assertEquals("INBOX", storage.getFolder(prefix + "INBOX").name)
        assertEquals(archive, storage.getFolder(prefix + archive).name)
    }

    private fun stored(id: String) = InMemoryBackendFolder("offline:$id", FolderType.REGULAR).also {
        it.extraNumbers["uidValidity"] = 42L
        storage.folders[id] = it
    }

    private fun refresh(vararg names: String, displayName: (String) -> String = { it.removePrefix(prefix) }) {
        val store = object : ImapStore by TestImapStore() {
            override val combinedPrefix = prefix
            override fun getFolders() = names.map { FolderListItem(it, displayName(it), FolderType.REGULAR) }
        }
        CommandRefreshFolderList(storage, store, logger).refreshFolderList()
    }
}

open class TestImapFolder(override val serverId: String) : ImapFolder {
    override var mode: OpenMode? = null
        protected set

    override val isOpen: Boolean
        get() = mode != null

    override var messageCount: Int = 0

    var wasExpunged: Boolean = false
        private set

    val isClosed: Boolean
        get() = mode == null

    private val messages = mutableMapOf<Long, Message>()
    private val messageFlags = mutableMapOf<Long, MutableSet<Flag>>()
    private var uidValidity: Long? = 1L

    fun addMessage(uid: Long, message: Message) {
        require(!messages.containsKey(uid)) {
            "Folder '$serverId' already contains a message with the UID $uid"
        }

        messages[uid] = message
        messageFlags[uid] = mutableSetOf()

        messageCount = messages.size
    }

    fun removeAllMessages() {
        messages.clear()
        messageFlags.clear()
    }

    fun setUidValidity(value: Long?) {
        uidValidity = value
    }

    override fun open(mode: OpenMode) {
        this.mode = mode
    }

    override fun close() {
        mode = null
    }

    override fun exists(): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getUidValidity() = uidValidity

    override fun getMessage(uid: String): ImapMessage {
        return createImapMessage(uid)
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
        require(start > 0)
        require(end >= start)
        require(end <= messages.size)

        return messages.keys.sortedDescending()
            .slice((start - 1) until end)
            .map { createImapMessage(uid = it.toString()) }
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
        if (messages.isEmpty()) return

        for (imapMessage in messages) {
            val uid = imapMessage.uid.toLong()

            val flags = messageFlags[uid].orEmpty().toSet()
            imapMessage.setFlags(flags, true)

            val storedMessage = this.messages[uid] ?: error("Message $uid not found")
            for (header in storedMessage.headers) {
                imapMessage.addHeader(header.name, header.value)
            }
            imapMessage.body = storedMessage.body

            listener?.onFetchResponse(imapMessage, isFirstResponse = true)
        }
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
        if (value) {
            for (messageFlagSet in messageFlags.values) {
                messageFlagSet.addAll(flags)
            }
        } else {
            for (messageFlagSet in messageFlags.values) {
                messageFlagSet.removeAll(flags)
            }
        }
    }

    override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
        for (message in messages) {
            val uid = message.uid.toLong()
            val messageFlagSet = messageFlags[uid] ?: error("Unknown message with UID $uid")
            if (value) {
                messageFlagSet.addAll(flags)
            } else {
                messageFlagSet.removeAll(flags)
            }
        }
    }

    override fun copyMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun moveMessages(messages: List<ImapMessage>, folder: ImapFolder): Map<String, String>? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun deleteMessages(messages: List<ImapMessage>) {
        setFlags(messages, setOf(Flag.DELETED), true)
    }

    override fun deleteAllMessages() {
        setFlagsForAllMessages(setOf(Flag.DELETED), true)
    }

    override fun expunge() {
        mode = OpenMode.READ_WRITE
        wasExpunged = true
    }

    override fun expungeUids(uids: List<String>) {
        throw UnsupportedOperationException("not implemented")
    }

    override fun create(folderType: FolderType): Boolean {
        throw UnsupportedOperationException("not implemented")
    }
}

class TestImapStore : ImapStore {
    private val folders = mutableMapOf<String, ImapFolder>()

    override val combinedPrefix: String?
        get() = throw UnsupportedOperationException("not implemented")

    fun addFolder(serverId: String): TestImapFolder {
        require(!folders.containsKey(serverId)) { "Folder '$serverId' already exists" }

        return TestImapFolder(serverId).also { folder ->
            folders[serverId] = folder
        }
    }

    fun addFolder(folder: ImapFolder) {
        val serverId = folder.serverId
        require(!folders.containsKey(serverId)) { "Folder '$serverId' already exists" }

        folders[serverId] = folder
    }

    override fun getFolder(name: String): ImapFolder {
        return folders[name] ?: error("Folder '$name' not found")
    }

    override fun getFolders(): List<FolderListItem> {
        return folders.values.map { folder ->
            FolderListItem(
                serverId = folder.serverId,
                name = "irrelevant",
                type = FolderType.REGULAR,
            )
        }
    }

    override fun checkSettings() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun closeAllConnections() {
        throw UnsupportedOperationException("not implemented")
    }

    override fun fetchImapPrefix() {
        throw UnsupportedOperationException("not implemented")
    }
}
