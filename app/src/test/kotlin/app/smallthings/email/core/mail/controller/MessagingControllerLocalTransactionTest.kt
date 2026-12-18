package app.smallthings.email.legacy.controller

import app.smallthings.email.legacy.storage.messages.createLocalFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMoveReceipt
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.backend.imap.ImapBackend
import app.smallthings.email.legacy.backend.imap.TestImapStore
import app.smallthings.email.legacy.backend.imap.TestImapFolder
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.legacy.notification.NewMailNotificationController
import app.smallthings.email.legacy.notification.NewMailNotificationManager
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.cache.TimeLimitedCache
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.mailstore.folder.DefaultOutboxFolderManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.testing.TestLogger
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.ConscryptMode
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mcp.backend.LegacyMailBackend
import app.smallthings.email.feature.mcp.backend.MailAccess
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailCommitGate
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMimeCodec
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.feature.mcp.runtime.McpHeldFolderTools
import app.smallthings.email.feature.mcp.runtime.MailToolExecutor
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.tools.McpToolCodec
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.AccountStorageHandler
import app.smallthings.email.feature.account.storage.fake.FakeStorage
import app.smallthings.email.feature.account.storage.fake.FakeStorageEditor
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.compat.html.cleaner.HtmlHeadProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.mailstore.AndroidStorageFilesProviderFactory
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingReplace
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingAppend
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.store.imap.ImapConnectionManager
import app.smallthings.email.legacy.mail.store.imap.ImapSettings
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.legacy.mail.store.imap.RealImapConnection
import app.smallthings.email.legacy.mail.store.imap.RealImapFolder
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.LegacyMailBackendFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.OutboxDeliveryException
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.OutboxDraftMoveResult
import app.smallthings.email.legacy.mailstore.OutboxSubmission
import app.smallthings.email.legacy.mailstore.SchemaDefinitionFactory
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SendState
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.isFalse
import app.smallthings.email.legacy.mailstore.MessageListCache
import app.smallthings.email.legacy.notification.NotificationStrategy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.koin.core.component.inject
import org.robolectric.annotation.SQLiteMode
import org.mockito.kotlin.*

/**
 * Real production controller + LocalStore + MessageStore + SQLite fixture.
 * Backend transport is a mock; these tests NEVER schedule delivery or access a server.
 * Unlike MCP's mocked admission tests, this verifies actual nested transaction behavior.
 */
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessagingControllerLocalTransactionTest : LegacyMailRobolectricTest() {
    private companion object {
        const val DRAFT_SERVER_FOLDER = "synthetic-remote-drafts"
    }

    private lateinit var controller: MessagingController
    private val saveData: SaveMessageDataCreator by inject()
    private lateinit var outboxManager: DefaultOutboxFolderManager
    private val messageLists: MessageListRepository by inject()
    private val notifications = mock<NotificationController>()
    private val notificationStrategy = mock<NotificationStrategy>()
    private val stores: MessageStoreManager by inject()
    private val localStores: LocalStoreProvider by inject()
    private val storageFiles: StorageFilesProviderFactory by inject()
    private val schemas: SchemaDefinitionFactory by inject()
    private val accounts: LegacyAccountManager by inject()
    private val backends: BackendManager by inject()
    private val backend = mock<Backend>()
    private val deleteDecider = mock<LocalDeleteOperationDecider>()
    private val accountId = AccountIdFactory.create()
    private lateinit var account: LegacyAccount
    private lateinit var localStore: LocalStore
    private lateinit var store: MessageStore
    private var draftsFolderId = -1L
    private val workers = Executors.newSingleThreadExecutor()
    private val observeEditor = AtomicBoolean(false)
    private val editorEnteredNativeSave = CountDownLatch(1)

    @Before
    fun setUp() {
        account = FakeLegacyAccount.create(id = accountId).copy(isFinishedSetup = true)
        whenever(accounts.findById(accountId)).thenAnswer { account }
        whenever(accounts.findAll()).thenAnswer { listOf(account) }
        whenever(backends.getBackend(accountId)).thenReturn(backend)
        whenever(backends.getReplayBackend(any())).thenAnswer { backends.getBackend(it.getArgument<LegacyAccount>(0).id) }
        whenever(backend.forUidValidity(any(), anyOrNull())).thenReturn(backend)
        whenever(backend.supportsUpload).thenAnswer {
            if (observeEditor.get()) editorEnteredNativeSave.countDown()
            false // Native offline draft path, so no remote pending commands are scheduled.
        }
        localStore = localStores.getInstance(accountId)
        store = stores.getMessageStore(accountId)
        draftsFolderId = localStore.createLocalFolder("Synthetic Drafts", FolderType.DRAFTS)
        check(draftsFolderId > 0)
        account = account.copy(draftsFolderId = draftsFolderId)
        outboxManager = spy(DefaultOutboxFolderManager(
            TestLogger(), localStores, TimeLimitedCache(), Dispatchers.IO,
        ))
        // TestApp supplies real storage. Construct the normal controller explicitly because
        // its app-level notification and message-list collaborators are not all TestApp bindings.
        controller = createController(notifications)
    }

    @After
    fun tearDown() {
        observeEditor.set(false)
        workers.shutdownNow()
        check(workers.awaitTermination(10, TimeUnit.SECONDS)) { "Synthetic editor did not stop" }
        if (::controller.isInitialized) controller.stop()
        autoClose()
    }

    private enum class DownloadChange { NONE, FLAG, MOVE, DELETE }

    @Test
    fun folderRefreshRequestsFullHistoryEvenWithAnOldAccountAge() {
        val serverId = "synthetic-sync-window"
        val folderId = store.createFolders(listOf(CreateFolderInfo(
            serverId = serverId,
            name = "Synthetic Inbox",
            type = FolderType.INBOX,
            settings = FolderSettings(50, true, false, false, false, false),
        ))).single()
        store.setMoreMessages(folderId, MoreMessages.TRUE)
        val storageHandler: AccountStorageHandler by inject()
        val editor = FakeStorageEditor()
        storageHandler.save(
            account.copy(lastFolderListRefreshTime = System.currentTimeMillis()),
            FakeStorage(),
            editor,
        )
        editor.putInt("$accountId.maximumPolledMessageAge", 7)
        editor.putBoolean("$accountId.syncRemoteDeletions", false)
        val stored = FakeStorage(editor.values.filterValues { it != null }.mapValues { requireNotNull(it.value) })
        account = storageHandler.load(accountId, stored)

        faultTrigger("load_more_limit", "UPDATE OF visible_limit", "folders")
        try {
            controller.loadMoreMessagesSynchronous(accountId, folderId)
        } finally {
            dropFaultTrigger("load_more_limit")
        }

        val config = argumentCaptor<SyncConfig>()
        verify(backend).sync(eq(serverId), config.capture(), any())
        assertNull(config.firstValue.earliestPollDate)
        assertFalse(config.firstValue.syncRemoteDeletions)
        assertEquals(50, store.getFolder(folderId) { it.visibleLimit })
        assertEquals(MoreMessages.TRUE, store.getFolder(folderId) { it.moreMessages })
        val backendFolder = LegacyMailBackendFolder(store, saveData, serverId)
        assertEquals(0, backendFolder.visibleLimit)
        assertEquals(BackendFolder.MoreMessages.UNKNOWN, backendFolder.getMoreMessages())
    }

    @Test fun mcpQueuedDownloadPublishesCompleteBodyOnce() = checkBoundDownload(DownloadChange.NONE)
    @Test fun mcpQueuedDownloadPreservesFlagsEditedDuringFetch() = checkBoundDownload(DownloadChange.FLAG)
    @Test fun mcpQueuedDownloadDiscardsBodyAfterMove() = checkBoundDownload(DownloadChange.MOVE)
    @Test fun mcpQueuedDownloadDiscardsBodyAfterDelete() = checkBoundDownload(DownloadChange.DELETE)

    @Test
    fun consumerLocalFolderFlagReportsSavedWithoutQueueingProviderWork(): Unit = runBlocking {
        val folder = localStore.createLocalFolder("Synthetic local stars", FolderType.REGULAR)
        val uid = "31"
        val message = mail("Local flag receipt").apply { this.uid = uid }
        store.saveRemoteMessage(folder, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL))
        whenever(backend.supportsFlags).thenReturn(true)
        val client = ConsumerTools(canTrash = false)
        val before = client.search(folder.toString()).single()
        val receipt = client.call("messages.set_flag", mapOf(
            "folder_id" to folder.toString(), "message_id" to before.getValue("message_id"),
            "flag" to "starred", "value" to true, "operation_id" to "local-star",
        ))
        assertTrue(checkNotNull(localStore.getFolder(folder).getMessage(uid)).isSet(Flag.FLAGGED))
        assertTrue(localStore.pendingCommands.isEmpty())
        verify(backend, never()).setFlag(any(), any(), any(), any())
        assertEquals("saved", receipt["status"])
        assertEquals(before["message_id"], McpWire.objectValue(receipt["message"])["message_id"])
    }

    @Test fun consumerMovesSpamToConfiguredTrashByListedIdAndRestoresIt() =
        checkConsumerFolderMove(ConsumerDestination.CONFIGURED_ID)

    @Test fun consumerMovesSpamByTrashRoleAndRestoresIt() =
        checkConsumerFolderMove(ConsumerDestination.CONFIGURED_ROLE)

    @Test fun consumerMovesSpamToNamedProviderFolderAndRestoresIt() =
        checkConsumerFolderMove(ConsumerDestination.PROVIDER_NAME)

    @Test fun consumerTrashesSpamWithDedicatedToolAndRestoresIt() =
        checkConsumerFolderMove(ConsumerDestination.TRASH_TOOL)

    private enum class ConsumerDestination { CONFIGURED_ID, CONFIGURED_ROLE, PROVIDER_NAME, TRASH_TOOL }

    // Exercise the public arguments and receipts with already-scoped access and real SQLite.
    // Only the provider is a test double; it assigns a different server UID at each hop.
    private fun checkConsumerFolderMove(destination: ConsumerDestination): Unit = runBlocking {
        fun folder(serverId: String, name: String, type: FolderType) = store.createFolders(listOf(CreateFolderInfo(
            serverId = serverId, name = name, type = type, settings = FolderSettings(25, true, false, false, false, false),
        ))).single().also { store.setFolderExtraNumber(it, "imapUidValidity", 1L) }
        val inbox = folder("mail/main", "Entrada", FolderType.INBOX)
        val spam = folder("mail/junk", "Indésirables", FolderType.SPAM)
        val trash = folder("mail/deleted", "Papierkorb", FolderType.REGULAR)
        val named = folder("mail/projects/2026", "Projects/2026", FolderType.ARCHIVE)
        val decoy = folder("mail/other", "Trash", FolderType.TRASH)
        account = account.copy(inboxFolderId = inbox, spamFolderId = spam, trashFolderId = trash)
        val subject = "Synthetic folder transfer"
        val msg = mail(subject).apply { uid = "41"; setFlag(Flag.FLAGGED, true) }
        store.saveRemoteMessage(spam, "41", saveData.createSaveMessageData(msg, MessageDownloadState.FULL))
        whenever(backend.supportsMove).thenReturn(true)
        whenever(deleteDecider.isDeleteImmediately(accountId, spam)).thenReturn(true)
        val namedTarget = destination == ConsumerDestination.PROVIDER_NAME
        val targetServer = if (namedTarget) "mail/projects/2026" else "mail/deleted"
        whenever(backend.moveMessages("mail/junk", targetServer, listOf("41"))).thenReturn(mapOf("41" to "71"))
        whenever(backend.moveMessages(targetServer, "mail/main", listOf("71"))).thenReturn(mapOf("71" to "83"))

        val id = accountId.toString()
        val client = ConsumerTools(canTrash = !namedTarget)
        var sequence = 0
        suspend fun move(key: Map<String, Any?>, to: Map<String, String>): Map<String, Any?> =
            client.call("messages.move", key + to + ("operation_id" to "fixture-move-${++sequence}"))

        val folders = mutableListOf<Map<String, Any?>>()
        var offset = 0
        do {
            val page = client.call("folders.list", mapOf("limit" to 2, "offset" to offset))
            assertEquals(id, page["account_id"])
            folders += (page.getValue("folders") as List<*>).map(McpWire::objectValue)
            val next = page["next_offset"] as? Int ?: break
            assertTrue(next > offset)
            offset = next
        } while (true)
        val listedSpam = folders.single { it["type"] == "spam" }.getValue("folder_id") as String
        val listedInbox = folders.single { it["type"] == "inbox" }.getValue("folder_id") as String
        val selected = when (destination) {
            ConsumerDestination.CONFIGURED_ID -> folders.single { "trash" in (it["configured_roles"] as? List<*> ?: emptyList<Any>()) }
            ConsumerDestination.CONFIGURED_ROLE, ConsumerDestination.TRASH_TOOL -> folders.single { it["name"] == "Papierkorb" }
            ConsumerDestination.PROVIDER_NAME -> folders.single { it["name"] == "Projects/2026" }
        }.getValue("folder_id") as String
        assertEquals((if (namedTarget) named else trash).toString(), selected)
        assertEquals(decoy.toString(), folders.single { it["name"] == "Trash" }["folder_id"])
        fun locator(row: Map<String, Any?>) = row.filterKeys { it in setOf("account_id", "folder_id", "message_id") }
        val original = locator(client.search(listedSpam).single())
        val to = if (destination == ConsumerDestination.CONFIGURED_ROLE) mapOf("destination_role" to "trash")
            else mapOf("destination_folder_id" to selected)
        val first = if (destination == ConsumerDestination.TRASH_TOOL) {
            client.call("messages.trash", original + ("operation_id" to "fixture-trash"))
        } else {
            move(original, to)
        }
        assertEquals("queued", first["status"])
        val moved = McpWire.objectValue(first["message"])
        assertEquals(id, moved["account_id"])
        assertEquals(selected, moved["folder_id"])
        assertTrue((moved.getValue("message_id") as String).toLong() > 0)
        assertTrue((first["version"] as String).isNotBlank())
        awaitConsumerReplay()
        assertEquals(moved, locator(client.search(selected).single()))
        assertTrue(client.search(listedSpam).isEmpty())
        assertTrue(client.search(decoy.toString()).isEmpty())
        val content = client.call("messages.read", moved)
        assertEquals(subject, content["subject"])
        assertTrue(content.getValue("body").toString().contains("Synthetic body: $subject"))
        assertEquals(true, content["starred"])
        assertEquals(false, content["read"])
        val unchanged = move(moved, mapOf("destination_folder_id" to selected))
        assertEquals("unchanged", unchanged["status"])
        assertEquals(moved, unchanged["message"])
        assertEquals(content["version"], unchanged["version"])

        val back = move(moved, mapOf("destination_folder_id" to listedInbox))
        assertEquals("queued", back["status"])
        val recovered = McpWire.objectValue(back["message"])
        assertEquals(id, recovered["account_id"])
        assertEquals(listedInbox, recovered["folder_id"])
        awaitConsumerReplay()
        assertTrue(client.search(selected).isEmpty())
        assertEquals(recovered, locator(client.search(listedInbox).single()))
        assertEquals(subject, client.call("messages.read", recovered)["subject"])
        verify(backend).moveMessages("mail/junk", targetServer, listOf("41"))
        verify(backend).moveMessages(targetServer, "mail/main", listOf("71"))
        verify(backend, never()).deleteMessages(any(), any())
        verify(backend, never()).deleteAllMessages(any())
        assertNoTransport()
    }

    private inner class ConsumerTools(canTrash: Boolean) {
        private val id = accountId.toString()
        private val access = MailAccess(setOf(id), mayMoveToTrash = canTrash)
        private val mail = LegacyMailBackend(accounts, stores, localStores, controller, MailMimeCodec(userAgent = { null }), Dispatchers.IO)
        private val tools = MailToolExecutor(mail)
        suspend fun call(name: String, args: Map<String, Any?>): Map<String, Any?> {
            val arguments = mapOf("connection_token" to "a".repeat(64), "account_id" to id) + args
            val command = McpToolCodec.parse(name, McpJson.parseObject(McpJson.encode(arguments))) as MailCommand
            return if (command is MailCommand.Mutate) {
                val prepared = tools.prepare(command, access)
                tools.mutationReceipt(mail.execute(access, prepared, MailCommitGate { fingerprint, write ->
                    assertEquals(prepared.fingerprint, fingerprint)
                    write()
                }))
            } else {
                tools.read(command, access)
            }
        }
        suspend fun search(folderId: String): List<Map<String, Any?>> {
            val result = call("messages.search", mapOf("folder_id" to folderId))
            return (result.getValue("messages") as List<*>).map(McpWire::objectValue)
        }
    }

    private fun awaitConsumerReplay() {
        val done = CountDownLatch(1)
        controller.putBackground("synthetic folder move barrier", null) { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    @Test fun consumerExplicitDeleteInSpamHonorsServerDeletePolicy() = checkConsumerExplicitDelete(DeletePolicy.ON_DELETE)
    @Test fun consumerExplicitDeleteInSpamHonorsLocalOnlyDeletePolicy() = checkConsumerExplicitDelete(DeletePolicy.NEVER)

    @Test
    fun consumerLocalTrashPermanentDeletionReportsDeletedWithoutRemoteWork(): Unit = runBlocking {
        val trash = localStore.createLocalFolder("Synthetic local Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash, deletePolicy = DeletePolicy.ON_DELETE)
        whenever(deleteDecider.isDeleteImmediately(accountId, trash)).thenReturn(true)
        val uid = "52"
        val msg = mail("Synthetic local-only removal").apply { this.uid = uid }
        store.saveRemoteMessage(trash, uid, saveData.createSaveMessageData(msg, MessageDownloadState.FULL))
        val client = ConsumerTools(canTrash = true)
        val original = client.search(trash.toString()).single()
        val receipt = client.call("messages.delete_permanently", mapOf("folder_id" to trash.toString(),
            "message_id" to original.getValue("message_id"), "operation_id" to "local-trash-delete"))
        assertTrue(client.search(trash.toString()).isEmpty())
        assertTrue(localStore.pendingCommands.isEmpty())
        verify(backend, never()).deleteMessages(any(), any())
        assertEquals(mapOf("status" to "deleted"), receipt)
        assertNoTransport()
    }

    @Test
    fun consumerSoftTrashUsesProviderMoveWhenNativeTrashIsUnavailable(): Unit = runBlocking {
        val source = remoteEmptyTarget("provider-projects")
        val trash = remoteEmptyTarget("provider-wastebasket")
        account = account.copy(trashFolderId = trash, deletePolicy = DeletePolicy.ON_DELETE, isMarkMessageAsReadOnDelete = true)
        whenever(backend.supportsMove).thenReturn(true)
        whenever(backend.supportsTrashFolder).thenReturn(false)
        whenever(backend.moveMessagesAndMarkAsRead("provider-projects", "provider-wastebasket", listOf("22")))
            .thenReturn(mapOf("22" to "48"))
        val msg = mail("Synthetic alternate Trash provider").apply { uid = "22" }
        store.saveRemoteMessage(source, "22", saveData.createSaveMessageData(msg, MessageDownloadState.FULL))
        val client = ConsumerTools(canTrash = true)
        val original = client.search(source.toString()).single()
        assertEquals(false, original.getValue("read"))
        val receipt = client.call("messages.trash", mapOf("folder_id" to original.getValue("folder_id"),
            "message_id" to original.getValue("message_id"), "operation_id" to "provider-fallback"))
        assertEquals("queued", receipt["status"])
        val destination = McpWire.objectValue(receipt.getValue("message"))
        awaitConsumerReplay()
        assertTrue(client.search(source.toString()).isEmpty())
        val kept = client.search(trash.toString()).single()
        assertEquals(trash.toString(), destination["folder_id"])
        assertEquals(kept["message_id"], destination["message_id"])
        assertEquals(true, kept["read"])
        assertEquals("Synthetic alternate Trash provider", client.call("messages.read", destination)["subject"])
        verify(backend).moveMessagesAndMarkAsRead("provider-projects", "provider-wastebasket", listOf("22"))
        verify(backend, never()).deleteMessages(any(), any())
        assertNoTransport()
    }

    private fun checkConsumerExplicitDelete(policy: DeletePolicy): Unit = runBlocking {
        val spam = remoteEmptyTarget("provider-junk")
        val trash = remoteEmptyTarget("provider-wastebasket")
        val regular = remoteEmptyTarget("provider-projects")
        account = account.copy(spamFolderId = spam, trashFolderId = trash, deletePolicy = policy)
        whenever(deleteDecider.isDeleteImmediately(accountId, spam)).thenReturn(true)
        val client = ConsumerTools(canTrash = true)
        val folders = (client.call("folders.list", emptyMap()).getValue("folders") as List<*>).map(McpWire::objectValue)
        fun eligibility(folderId: Long) = folders.single { it["folder_id"] == folderId.toString() }["can_delete_immediately"]
        assertEquals(true, eligibility(spam))
        assertEquals(false, eligibility(regular))
        fun seed(folderId: Long, uid: String) {
            val message = mail("Synthetic permanent removal").apply { this.uid = uid }
            store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL))
        }
        seed(spam, "21")
        seed(regular, "22")
        suspend fun action(tool: String, folderId: Long, operation: String): Map<String, Any?> {
            val message = client.search(folderId.toString()).single()
            return client.call(tool, mapOf("folder_id" to message.getValue("folder_id"),
                "message_id" to message.getValue("message_id"), "operation_id" to operation))
        }
        val keep = client.search(regular.toString()).single()
        val rejected = runCatching { action("messages.delete_permanently", regular, "ineligible-permanent") }.exceptionOrNull()
        assertEquals("permanent_delete_not_available", (rejected as? MailBackendException)?.code)
        if (policy == DeletePolicy.ON_DELETE) {
            whenever(backend.supportsTrashFolder).thenReturn(false)
            whenever(backend.supportsMove).thenReturn(false)
            val error = runCatching { action("messages.trash", regular, "unsupported-trash") }.exceptionOrNull()
            assertEquals("move_not_supported", (error as? MailBackendException)?.code)
        }
        assertEquals(listOf(keep), client.search(regular.toString()))
        assertTrue(localStore.pendingCommands.isEmpty())
        val receipt = action("messages.delete_permanently", spam, "explicit-permanent")
        assertEquals(mapOf("status" to if (policy == DeletePolicy.NEVER) "deleted" else "queued"), receipt)
        awaitConsumerReplay()
        assertTrue(client.search(spam.toString()).isEmpty())
        assertTrue(client.search(trash.toString()).isEmpty())
        assertEquals(listOf(keep), client.search(regular.toString()))
        if (policy == DeletePolicy.ON_DELETE) {
            verify(backend).deleteMessages("provider-junk", listOf("21"))
        } else {
            verify(backend, never()).deleteMessages(any(), any())
        }
        verify(backend, never()).deleteMessages(eq("provider-projects"), any())
        verify(backend, never()).deleteAllMessages(any())
        verify(backend, never()).moveMessages(any(), any(), any())
        assertTrue(localStore.pendingCommands.isEmpty())
        assertNoTransport()
    }

    private fun checkBoundDownload(change: DownloadChange): Unit = runBlocking {
        val folder = remoteDrafts()
        val destination = localStore.createLocalFolder("Synthetic transfer", FolderType.REGULAR)
        val uid = "17"
        store.setFolderExtraNumber(folder, "imapUidValidity", 5L)
        val partial = mail("Cached portion").apply { this.uid = uid }
        store.saveRemoteMessage(folder, uid, saveData.createSaveMessageData(partial, MessageDownloadState.PARTIAL))
        val key = MailKey(accountId.toString(), folder, localStore.getFolder(folder).getMessage(uid)!!.databaseId)
        val access = MailAccess(setOf(key.accountId))
        val mcp = LegacyMailBackend(accounts, stores, localStores, controller, MailMimeCodec(userAgent = { null }), Dispatchers.IO)
        val before = mcp.read(access, key)
        assertFalse(before.complete)
        assertTrue(before.body.contains("Cached portion"))
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val barrier = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val changes = java.util.concurrent.atomic.AtomicInteger()
        val callbackFailure = AtomicReference<Throwable?>()
        val listener = MessageListChangedListener { changes.incrementAndGet() }
        whenever(backend.fetchBoundCompleteMessage(eq(DRAFT_SERVER_FOLDER), eq(uid), eq(5L), any())).thenAnswer { call ->
            calls.incrementAndGet()
            entered.countDown()
            try {
                check(resume.await(10, TimeUnit.SECONDS)) { "Timed out waiting for synthetic message change" }
                call.getArgument<(Message) -> Unit>(3)(mail("Complete downloaded body").apply { this.uid = uid })
            } catch (failure: Throwable) {
                callbackFailure.set(failure)
                throw failure
            }
            Unit
        }
        val admit = MailCommitGate { _, write -> write() }
        messageLists.addListener(accountId, listener)
        try {
            val operation = mcp.prepare(access, MailMutation.DownloadComplete(key, checkNotNull(before.downloadVersion)))
            assertEquals("accepted", mcp.execute(access, operation, admit).status)
            check(entered.await(10, TimeUnit.SECONDS)) { "Controller did not dequeue the explicit download" }
            val movedId = when (change) {
                DownloadChange.NONE -> null
                DownloadChange.FLAG -> { store.setFlag(listOf(key.messageId), Flag.FLAGGED, true); null }
                DownloadChange.DELETE -> { store.destroyMessages(folder, listOf(uid)); null }
                DownloadChange.MOVE -> store.moveMessage(key.messageId, destination)
            }
            val beforePublication = changes.get()
            resume.countDown()
            controller.putBackground("synthetic publication barrier", null) { barrier.countDown() }
            check(barrier.await(10, TimeUnit.SECONDS)) { "Controller did not finish processing the download" }
            callbackFailure.get()?.let { throw it }
            assertEquals(1, calls.get())
            if (change == DownloadChange.NONE || change == DownloadChange.FLAG) {
                val after = mcp.read(access, key)
                assertTrue(after.complete)
                assertTrue(after.body.contains("Complete downloaded body"))
                assertEquals(change == DownloadChange.FLAG, after.message.starred)
                assertEquals(beforePublication + 1, changes.get())
                val repeated = mcp.prepare(access, MailMutation.DownloadComplete(key, checkNotNull(after.downloadVersion)))
                assertEquals("already_complete", mcp.execute(access, repeated, admit).status)
                val repeatBarrier = CountDownLatch(1)
                controller.putBackground("synthetic repeat barrier", null) { repeatBarrier.countDown() }
                check(repeatBarrier.await(10, TimeUnit.SECONDS))
                assertEquals(1, calls.get())
                assertEquals(beforePublication + 1, changes.get())
            } else {
                val error = runCatching { mcp.read(access, key) }.exceptionOrNull()
                assertEquals("message_not_found", (error as? MailBackendException)?.code)
                assertEquals(beforePublication, changes.get())
                if (movedId != null) {
                    val moved = mcp.read(access, key.copy(folderId = destination, messageId = movedId))
                    assertFalse(moved.complete)
                    assertTrue(moved.body.contains("Cached portion"))
                }
            }
            assertNoTransport()
        } finally {
            resume.countDown()
            messageLists.removeListener(listener)
        }
    }

    @Test
    fun swipePreparationLeavesSelectedReadAuthoritativeAfterStarDeleteAndMove() {
        val sourceFolder = remoteDrafts()
        val destination = localStore.createLocalFolder("Synthetic destination", FolderType.REGULAR)
        val folder = localStore.getFolder(sourceFolder)
        for (change in listOf("star", "delete", "move")) {
            val message = mail("Synthetic swipe target").apply { setHeader("Content-Type", "text/html; charset=utf-8") }
            store.saveRemoteMessage(sourceFolder, change, saveData.createSaveMessageData(message, MessageDownloadState.FULL, change))
            val advisory = kotlin.requireNotNull(folder.getSmallCachedHtmlForReader(change))
            assertNotNull(advisory.body)
            val stored = kotlin.requireNotNull(folder.getMessage(change))
            assertFalse(stored.isSet(Flag.SEEN))
            assertFalse(stored.isSet(Flag.FLAGGED))
            when (change) {
                "star" -> store.setFlag(listOf(advisory.databaseId), Flag.FLAGGED, true)
                "delete" -> kotlin.requireNotNull(folder.getMessage(change)).delete()
                "move" -> store.moveMessage(advisory.databaseId, destination)
            }

            val selected = controller.loadMessage(accountId, sourceFolder, change)
            assertNotSame(advisory, selected)
            if (change == "star") {
                assertTrue(selected.isSet(Flag.FLAGGED))
                assertFalse(selected.isSet(Flag.SEEN))
            } else {
                assertTrue(selected.isSet(Flag.DELETED))
                assertNull(selected.body)
            }
        }
        assertNoTransport()
    }

    @Test
    fun swipeSingleRootReadsOnceAndKeepsExactTypedAdmission() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        for ((index, type) in listOf("text/plain", "text/html").withIndex()) {
            val uid = "single-root-$index"
            val original = mail("Résumé $index").apply { setHeader("Content-Type", "$type; charset=utf-8") }
            store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(original, MessageDownloadState.FULL, uid))
            val expected = kotlin.requireNotNull(folder.getSmallCachedReaderBody(uid, type))
            localStore.database.execute(true) { db ->
                db.execSQL("UPDATE messages SET mime_type=upper(mime_type) WHERE id=?", arrayOf<Any>(expected.databaseId))
                db.execSQL("UPDATE message_parts SET mime_type=upper(mime_type) WHERE id=?", arrayOf<Any>(expected.messagePartId))
            }
            val (result, reads) = countedReaderReads(folderId) { it.getSmallCachedSwipeBody(uid) }
            val actual = kotlin.requireNotNull(result)
            assertEquals(1, reads)
            assertEquals(expected.databaseId, actual.databaseId)
            assertEquals(expected.messagePartId, actual.messagePartId)
            assertEquals(MessageExtractor.getTextFromPart(expected), MessageExtractor.getTextFromPart(actual))
            assertTrue(actual.isMimeType(type))
            assertFalse(kotlin.requireNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
            val other = if (type == "text/plain") "text/html" else "text/plain"
            val (wrongType, typedReads) = countedReaderReads(folderId) { it.getSmallCachedReaderBody(uid, other) }
            assertNull(wrongType)
            assertEquals(1, typedReads)
            for (invalid in listOf("TEXT/PLAIN", "application/octet-stream")) {
                val (rejected, invalidReads) = countedReaderReads(folderId) { it.getSmallCachedReaderBody(uid, invalid) }
                assertNull(rejected)
                assertEquals(0, invalidReads)
            }
        }
        assertNoTransport()
    }

    @Test
    fun unindexedHistoricStoreBoundsPreparationUntilAccountCompaction() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "historic-leaf"
        val original = mail("Existing body").apply { setHeader("Content-Type", "text/html; charset=utf-8") }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(original, MessageDownloadState.FULL, uid))
        localStore.database.execute(true) { db ->
            db.execSQL("DROP INDEX message_parts_child_parent")
        }
        val small = kotlin.requireNotNull(folder.getSmallCachedSwipeBody(uid))
        localStore.database.execute(true) { db ->
            repeat(256) {
                db.execSQL("INSERT INTO message_parts(type, parent, seq, data_location) VALUES (0, -1, 0, 0)")
            }
        }
        assertNull(folder.getSmallCachedSwipeBody(uid))
        assertNull(folder.getIdleInboxHtml(uid))
        val selected = controller.loadMessage(accountId, folderId, uid)
        assertEquals(MessageExtractor.getTextFromPart(small), MessageExtractor.getTextFromPart(selected))
        assertFalse(selected.isSet(Flag.SEEN))

        store.compact()

        val restored = kotlin.requireNotNull(folder.getSmallCachedSwipeBody(uid))
        assertEquals(small.databaseId, restored.databaseId)
        assertEquals(small.readerBodyStamp, restored.readerBodyStamp)
        assertEquals(MessageExtractor.getTextFromPart(small), MessageExtractor.getTextFromPart(restored))
        assertNoTransport()
    }

    @Test
    fun isolatedRootRejectsCrossRootParentAndDisconnectedRootMember() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        for (crossRoot in listOf(true, false)) {
            val uid = "malformed-root-$crossRoot"
            val original = mail("Bounded body").apply { setHeader("Content-Type", "text/html; charset=utf-8") }
            store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(original, MessageDownloadState.FULL, uid))
            val root = kotlin.requireNotNull(folder.getSmallCachedReaderBody(uid, "text/html")).messagePartId
            localStore.database.execute(true) { db ->
                val other = root + 100_000
                db.execSQL(
                    "INSERT INTO message_parts (root, parent, type, seq, data_location) VALUES (?, ?, 0, 1, 0)",
                    if (crossRoot) arrayOf<Any>(other, root) else arrayOf<Any>(root, other),
                )
            }
            assertNull(folder.getSmallCachedHtmlForReader(uid))
            assertNull(folder.getSmallCachedSwipeBody(uid))
            assertNull(folder.getIdleInboxHtml(uid))
            assertFalse(kotlin.requireNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
        }
        assertNoTransport()
    }

    @Test
    fun swipeSingleRootRejectsHeaderMismatchAndBoundViolationsBeforeFallback() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val mutations = listOf<Pair<String, Any?>>(
            // Both MIME types are permitted, but a plain stored row cannot claim an HTML header.
            "header=?" to "Content-Type: text/html; charset=utf-8\r\n\r\n".toByteArray(),
            "mime_type=?" to "text/html",
            "header=zeroblob(32769)" to null,
            "data=zeroblob(131073)" to null,
            "data=zeroblob(0)" to null,
            "decoded_body_size=131073" to null,
            "encoding=?" to "x".repeat(65),
        )
        mutations.forEachIndexed { index, (mutation, value) ->
            val uid = "rejected-root-$index"
            val original = mail("Bounded body")
            store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(original, MessageDownloadState.FULL, uid))
            val valid = kotlin.requireNotNull(folder.getSmallCachedReaderBody(uid, "text/plain"))
            localStore.database.execute(true) { db ->
                val args = if (value == null) arrayOf<Any>(valid.messagePartId) else arrayOf(value, valid.messagePartId)
                db.execSQL("UPDATE message_parts SET $mutation WHERE id=?", args)
            }
            val (result, reads) = countedReaderReads(folderId) { it.getSmallCachedSwipeBody(uid) }
            assertNull("mutation $index", result)
            assertEquals(2, reads)
            assertFalse(kotlin.requireNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
        }
        assertNoTransport()
    }

    @Test
    fun swipeAlternativeStillUsesBoundedMimeFallbackWithTwoReads() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "two-read-alternative"
        val raw = listOf(
            "From: reader@example.invalid", "MIME-Version: 1.0",
            "Content-Type: multipart/alternative; boundary=alt", "",
            "--alt", "Content-Type: text/plain; charset=utf-8", "", "Plain branch",
            "--alt", "Content-Type: text/html; charset=windows-1252",
            "Content-Transfer-Encoding: quoted-printable", "", "<p>Caf=E9 branch</p>",
            "--alt--", "",
        ).joinToString("\r\n")
        val original = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(original, MessageDownloadState.FULL, uid))
        val (result, reads) = countedReaderReads(folderId) { it.getSmallCachedSwipeBody(uid) }
        val actual = kotlin.requireNotNull(result)
        assertEquals(2, reads)
        assertTrue(actual.isMimeType("multipart/alternative"))
        val parts = (actual.body as MimeMultipart).bodyParts
        assertEquals(2, parts.size)
        assertTrue(MessageExtractor.getTextFromPart(parts[0]).contains("Plain branch"))
        assertTrue(MessageExtractor.getTextFromPart(parts[1]).contains("Café branch"))
        assertFalse(kotlin.requireNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET data=zeroblob(131072) WHERE root=? AND mime_type='text/html'",
                arrayOf<Any>(actual.messagePartId))
        }
        val (oversized, fallbackReads) = countedReaderReads(folderId) { it.getSmallCachedSwipeBody(uid) }
        assertNull(oversized)
        assertEquals(2, fallbackReads)
        assertNoTransport()
    }

    /** Spy only the lock boundary; each production callback still executes its real native SQLite SELECT. */
    private fun <T> countedReaderReads(folderId: Long, read: (app.smallthings.email.legacy.mailstore.LocalFolder) -> T): Pair<T, Int> {
        val database = spy(localStore.database)
        val observedStore = spy(localStore)
        doReturn(database).whenever(observedStore).database
        val observedFolder = app.smallthings.email.legacy.mailstore.LocalFolder(
            observedStore, folderId, mock(), FakeLocalMessageUidPrefixProvider(),
        )
        clearInvocations(database)
        val result = read(observedFolder)
        val reads = org.mockito.Mockito.mockingDetails(database).invocations.count { it.method.name == "execute" }
        return result to reads
    }

    @Test
    fun readerActionSourceRequiresExactStoredFolderUidRowAndRootAcrossReadAndDeletion() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val other = localStore.getFolder(localStore.createLocalFolder("Other synthetic folder", FolderType.REGULAR))
        fun save(uid: String) = mail("Local action source").let { message ->
            store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
            val cached = kotlin.checkNotNull(folder.getSmallCachedReaderBody(uid, "text/plain"))
            kotlin.checkNotNull(folder.getMessage(uid)).also { stored ->
                assertEquals(uid, stored.uid)
                assertEquals(cached.databaseId, stored.databaseId)
                assertEquals(cached.messagePartId, stored.messagePartId)
            }
        }
        val first = save("reader-action-first")
        val second = save("reader-action-second")
        assertTrue(folder.hasReaderActionSource(first.uid, first.databaseId, first.messagePartId))
        assertFalse(folder.hasReaderActionSource(second.uid, first.databaseId, first.messagePartId))
        assertFalse(folder.hasReaderActionSource(first.uid, second.databaseId, first.messagePartId))
        assertFalse(folder.hasReaderActionSource(first.uid, first.databaseId, second.messagePartId))
        assertFalse(other.hasReaderActionSource(first.uid, first.databaseId, first.messagePartId))
        assertFalse(folder.hasReaderActionHeader(second.uid, second.databaseId))
        fun renameSecond(uid: String) {
            localStore.database.execute(true) { db ->
                db.execSQL("UPDATE messages SET uid = ? WHERE id = ?", arrayOf<Any>(uid, second.databaseId))
            }
        }
        try {
            renameSecond(first.uid)
            assertFalse(folder.hasReaderActionSource(first.uid, first.databaseId, first.messagePartId))
            assertFalse(folder.hasReaderActionSource(first.uid, second.databaseId, second.messagePartId))
        } finally {
            renameSecond(second.uid)
        }
        store.setFlag(listOf(first.databaseId), Flag.SEEN, true)
        assertTrue(folder.hasReaderActionSource(first.uid, first.databaseId, first.messagePartId))
        kotlin.checkNotNull(folder.getMessage(first.uid)).delete()
        assertFalse(folder.hasReaderActionSource(first.uid, first.databaseId, first.messagePartId))
        assertTrue(folder.hasReaderActionSource(second.uid, second.databaseId, second.messagePartId))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET message_part_id = NULL WHERE id = ?", arrayOf<Any>(second.databaseId))
        }
        assertFalse(folder.hasReaderActionSource(second.uid, second.databaseId, 0L))
        assertFalse(folder.hasReaderActionSource(second.uid, second.databaseId, second.messagePartId))
        assertTrue(folder.hasReaderActionHeader(second.uid, second.databaseId))
        assertFalse(folder.hasReaderActionHeader(first.uid, second.databaseId))
        assertFalse(other.hasReaderActionHeader(second.uid, second.databaseId))
        kotlin.checkNotNull(folder.getMessage(second.uid)).delete()
        assertFalse(folder.hasReaderActionHeader(second.uid, second.databaseId))
        assertNoTransport()
    }

    @Test
    fun swipeEnvelopeAndPlainBodyAreLocalBoundedAndNeverMarkOpened() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "synthetic-offline-swipe"
        val message = mail("Non-ASCII body Résumé")
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
        val part = kotlin.checkNotNull(folder.getSmallCachedReaderBody(uid, "text/plain"))
        assertTrue(app.smallthings.email.legacy.mail.internet.MessageExtractor.getTextFromPart(part).contains("Résumé"))
        assertNull(folder.getSmallCachedReaderBody(uid, "text/html"))
        assertNull(folder.getSmallCachedReaderBody(uid, "application/octet-stream"))
        assertNull(folder.getReaderNeighborEnvelope(uid, part.databaseId + 1))
        val envelope = kotlin.checkNotNull(folder.getReaderNeighborEnvelope(uid, part.databaseId))
        assertFalse(envelope.isSet(Flag.SEEN))
        assertFalse(kotlin.checkNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET cc_list = zeroblob(9000) WHERE id = ?", arrayOf<Any>(part.databaseId))
        }
        assertNull(folder.getReaderNeighborEnvelope(uid, part.databaseId))
        assertNoTransport()
    }

    @Test
    fun boundedStoredAlternativeWarmsSelectedHtmlWithoutChangingPlainOrPassiveAdmission() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "simple-alternative"
        val raw = listOf(
            "From: reader@example.invalid", "MIME-Version: 1.0",
            "Content-Type: multipart/alternative; boundary=alt", "",
            "--alt", "Content-Type: text/plain; charset=utf-8", "", "Plain branch",
            "--alt", "Content-Type: text/html; charset=windows-1252",
            "Content-Transfer-Encoding: quoted-printable", "", "<p>Caf=E9 branch</p><script>bad()</script>",
            "--alt--", "",
        ).joinToString("\r\n")
        val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
        assertNull(folder.getSmallCachedReaderBody(uid, "text/html"))
        assertNull(folder.getSmallCachedReaderBody(uid, "text/plain"))
        val advisory = kotlin.requireNotNull(folder.getSmallCachedHtmlForReader(uid))
        val selected = controller.loadMessage(accountId, folderId, uid)
        assertEquals(selected.databaseId, advisory.databaseId)
        assertEquals(selected.messagePartId, advisory.messagePartId)
        val attachmentInfo: AttachmentInfoExtractor by inject()
        val processor = HtmlProcessor(setOf("reader"), object : HtmlHeadProvider { override val headHtml = "" })
        val settings = HtmlSettings(useDarkMode = false)
        val processors = mock<HtmlProcessorFactory>()
        whenever(processors.create(settings)).thenReturn(processor)
        val extractor = MessageViewInfoExtractorFactory(attachmentInfo, processors, TestCoreResourceProvider()).create(settings)
        val cache = ReaderHtmlCache.shared
        cache.clear()
        try {
            val owner = kotlin.requireNotNull(cache.messageAtGeneration(cache.currentGeneration(), accountId.toString(), folderId, selected.databaseId, uid))
            val phases = mutableListOf<String>()
            val cold = extractor.extractMessageForView(selected, null, false)
            val swipe = kotlin.requireNotNull(folder.getSmallCachedSwipeBody(uid))
            assertEquals(selected.messagePartId, swipe.messagePartId)
            assertEquals(cold.text, extractor.passiveReaderDocumentHtml(swipe, owner) { true })
            assertFalse(kotlin.requireNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
            val prepared = extractor.prepareReaderDocumentHtml(advisory, owner) { true }
            assertSame(prepared, extractor.passiveReaderDocumentHtml(swipe, owner) { true })
            val warm = extractor.extractMessageForView(selected, null, false, owner.withQaObserver { phases.add(it) })
            assertTrue(kotlin.requireNotNull(cold.text).contains("Café branch"))
            assertFalse(kotlin.requireNotNull(cold.text).contains("<script"))
            assertEquals(cold.text, prepared)
            assertEquals(prepared, warm.text)
            assertTrue("cache-hit" in phases)
            assertTrue(kotlin.requireNotNull(warm.textPlainFormatted).contains("Plain branch"))

            val replacement = "<p>Updated HTML branch</p>".toByteArray()
            localStore.database.execute(true) { db ->
                db.execSQL("UPDATE message_parts SET data=?, decoded_body_size=? WHERE root=? AND mime_type='text/html'",
                    arrayOf<Any>(replacement, replacement.size, advisory.messagePartId))
            }
            phases.clear()
            val updated = controller.loadMessage(accountId, folderId, uid)
            val refreshed = extractor.extractMessageForView(updated, null, false, owner.withQaObserver { phases.add(it) })
            assertTrue(kotlin.requireNotNull(refreshed.text).contains("Updated HTML branch"))
            val freshSwipe = kotlin.requireNotNull(folder.getSmallCachedSwipeBody(uid))
            assertEquals(refreshed.text, extractor.passiveReaderDocumentHtml(freshSwipe, owner) { true })
            assertFalse("cache-hit" in phases)
        } finally {
            cache.clear()
        }
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET data=zeroblob(131072) WHERE root=? AND mime_type='text/html'",
                arrayOf<Any>(advisory.messagePartId))
        }
        assertNull(folder.getSmallCachedHtmlForReader(uid))
        assertNull(folder.getSmallCachedSwipeBody(uid))
        assertNoTransport()
    }

    @Test
    fun inlineReaderBodyRequiresTheSameStoredRevisionAfterFetchingMime() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "synthetic-inline-reader-revision"
        val message = mail("Initial").apply { setHeader("Content-Type", "text/html; charset=utf-8") }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))

        val warmed = kotlin.requireNotNull(folder.getSmallCachedSwipeBody(uid))
        val warmStamp = kotlin.requireNotNull(warmed.readerBodyStamp)
        val firstRead = kotlin.requireNotNull(folder.getReaderMessage(uid))
        assertNull(firstRead.readerBodyStamp)
        assertTrue(folder.fetchReaderBody(firstRead))
        assertEquals(warmStamp, firstRead.readerBodyStamp)

        val racedRead = kotlin.requireNotNull(folder.getReaderMessage(uid))
        localStore.database.execute(true) { database ->
            database.execSQL("UPDATE message_parts SET data = X'42', decoded_body_size = 1 WHERE id = ?",
                arrayOf<Any>(warmed.messagePartId))
        }
        assertFalse(folder.fetchReaderBody(racedRead))
        assertNull(racedRead.readerBodyStamp)
        val retry = kotlin.requireNotNull(folder.getReaderMessage(uid))
        assertTrue(folder.fetchReaderBody(retry))
        assertEquals(warmed.messagePartId, retry.messagePartId)
        assertNotEquals(warmStamp, retry.readerBodyStamp)

        val senderRace = kotlin.requireNotNull(folder.getReaderMessage(uid))
        localStore.database.execute(true) { database ->
            database.execSQL("UPDATE messages SET sender_list = ? WHERE id = ?",
                arrayOf<Any>(app.smallthings.email.legacy.mail.Address.pack(
                    arrayOf(app.smallthings.email.legacy.mail.Address("changed@example.invalid")),
                ), warmed.databaseId))
        }
        assertFalse(folder.fetchReaderBody(senderRace))
        assertNull(senderRace.readerBodyStamp)
        assertNoTransport()
    }

    @Test
    fun htmlLookaheadSkipsOversizedRootHeaderAndDoesNotLoadDisplayEnvelope() {
        val folderId = remoteDrafts()
        val folder = localStore.getFolder(folderId)
        val uid = "synthetic-bounded-lookahead"
        val message = mail("Résumé").apply { setHeader("Content-Type", "text/html; charset=utf-8") }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
        val initial = kotlin.requireNotNull(folder.getSmallCachedHtmlForReader(uid))
        val decoded = app.smallthings.email.legacy.mail.internet.MessageExtractor.getTextFromPart(initial)
        assertTrue(decoded.contains("Résumé"))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET preview = zeroblob(2097152), cc_list = zeroblob(2097152) WHERE id = ?",
                arrayOf(initial.databaseId))
        }
        val advisory = kotlin.requireNotNull(folder.getSmallCachedHtmlForReader(uid))
        assertEquals(initial.databaseId, advisory.databaseId)
        assertEquals(decoded, app.smallthings.email.legacy.mail.internet.MessageExtractor.getTextFromPart(advisory))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET header = zeroblob(32769) " +
                "WHERE id = (SELECT message_part_id FROM messages WHERE id = ?)", arrayOf(initial.databaseId))
        }
        assertNull(folder.getSmallCachedHtmlForReader(uid))
        assertNoTransport()
    }

    @Test
    fun htmlLookaheadDecodesWindows1252QuotedPrintableLikeNormalMessage() {
        val folderId = remoteDrafts()
        val uid = "synthetic-html-charset"
        val encoded = "<p>Caf=E9: =\r\n=80 5</p>".toByteArray(Charsets.US_ASCII)
        val message = mail("Synthetic currency").apply {
            setHeader("Content-Type", "text/html; charset=windows-1252")
            setHeader("Content-Transfer-Encoding", "quoted-printable")
            body = BinaryMemoryBody(encoded, "quoted-printable")
        }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))

        val advisory = kotlin.requireNotNull(localStore.getFolder(folderId).getSmallCachedHtmlForReader(uid))
        val selected = controller.loadMessage(accountId, folderId, uid)
        val selectedHtml = MessageExtractor.getTextFromPart(selected)
        assertEquals("<p>Café: € 5</p>", selectedHtml)
        assertEquals(selectedHtml, MessageExtractor.getTextFromPart(advisory))
        assertEquals(selected.databaseId, advisory.databaseId)
        assertNoTransport()
    }

    @Test
    fun ordinaryComposerSaveCannotChangeDraftBetweenValidationAndOutboxCommit() {
        val draftId = saveDraft("Approved")
        val ordinarySave = AtomicReference<java.util.concurrent.Future<Long>>()
        var queuedId = -1L

        controller.runLocalMessageTransaction(accountId) {
            val approved = loadDraft(draftId)
            val approvedRoot = approved.messagePartId
            observeEditor.set(true)
            ordinarySave.set(workers.submit<Long> { saveDraft("Edited after approval", draftId) })
            assertTrue("Ordinary DraftOperations.saveDraft was not reached",
                editorEnteredNativeSave.await(10, TimeUnit.SECONDS))
            try {
                ordinarySave.get().get(250, TimeUnit.MILLISECONDS)
                fail("Ordinary editor wrote through an active approval/queue transaction")
            } catch (_: TimeoutException) {
                // A real normal composer save is blocked while this transaction owns SQLite.
            }
            assertEquals(approvedRoot, loadDraft(draftId).messagePartId)
            assertEquals("Approved", loadDraft(draftId).subject)
            queuedId = controller.queueMessageForSending(accountId, mail("Approved"), "Approved")
        }

        assertEquals(draftId, ordinarySave.get().get(10, TimeUnit.SECONDS))
        assertEquals("Edited after approval", loadDraft(draftId).subject)
        assertEquals("Approved", messageSubject(queuedId))
        assertEquals(SendState.READY, localStore.outboxStateRepository.getOutboxState(queuedId).sendState)
        assertNoTransport()
    }

    @Test
    fun successfulQueuePersistsNormalOutboxStateAndLeavesDraft() {
        val draftId = saveDraft("Source")
        val queuedId = controller.runLocalMessageTransaction(accountId) {
            controller.queueMessageForSending(accountId, mail("Outgoing"), "Outgoing")
        }

        val outboxFolderId = store.getMessages("messages.id = ?", arrayOf(queuedId.toString()), "messages.id") {
            it.folderId
        }.single()
        assertEquals(FolderType.OUTBOX, store.getFolder(outboxFolderId) { it.type })
        assertEquals("Outgoing", messageSubject(queuedId))
        assertEquals(SendState.READY, localStore.outboxStateRepository.getOutboxState(queuedId).sendState)
        assertEquals("Source", loadDraft(draftId).subject)
        assertNoTransport()
    }

    @Test
    fun decryptedSubjectCacheMergesLatestFlagsAndRejectsStaleOrNestedWrites() {
        val id = saveDraft("Original")
        val stale = loadDraft(id)
        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET header = header WHERE id = ${stale.messagePartId}")
        }
        stale.setCachedDecryptedSubject("Old revision")
        assertFalse(stale.hasCachedDecryptedSubject())
        val first = loadDraft(id)
        val second = loadDraft(id)
        val annotations = app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations()
        annotations.put(first, app.smallthings.email.legacy.mailstore.CryptoResultAnnotation.createOpenPgpCanceledAnnotation())
        assertTrue(annotations.has(first))
        assertFalse(annotations.has(second))
        localStore.database.execute(true) {
            first.setCachedDecryptedSubject("Nested")
            it.execSQL("UPDATE messages SET flags = flags || ',X_SEND_FAILED,UNKNOWN_TOKEN' WHERE id = $id")
        }
        assertFalse(first.hasCachedDecryptedSubject())
        assertEquals("Original", messageSubject(id))
        first.setCachedDecryptedSubject("Winner")
        second.setCachedDecryptedSubject("Late")
        assertTrue(first.hasCachedDecryptedSubject())
        assertFalse(second.hasCachedDecryptedSubject())
        assertEquals("Winner", messageSubject(id))
        val flags = localStore.database.execute(false) { db ->
            db.rawQuery("SELECT flags FROM messages WHERE id = $id", null).use {
                check(it.moveToFirst())
                it.getString(0)
            }
        }
        assertTrue(flags.endsWith(",X_SEND_FAILED,UNKNOWN_TOKEN,X_SUBJECT_DECRYPTED"))
        assertNoTransport()
    }

    @Test
    fun failedDecryptedSubjectCacheWriteLeavesFlagsAndSubjectRetryable() {
        val messageId = saveDraft("Synthetic original subject")
        val message = loadDraft(messageId)
        val originalFlags = message.flags.toSet()
        val protectedSubject = "Synthetic protected subject"
        assertFalse(message.hasCachedDecryptedSubject())
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_subject_cache BEFORE UPDATE OF subject ON messages " +
                "WHEN OLD.id = $messageId BEGIN SELECT RAISE(ABORT, 'synthetic write failure'); END")
        }
        try {
            assertThrows(SQLiteException::class.java) { message.setCachedDecryptedSubject(protectedSubject) }
            val persisted = loadDraft(messageId)
            assertEquals(originalFlags, persisted.flags)
            assertEquals("Synthetic original subject", persisted.subject)
            assertEquals("The same message should still be eligible to cache", originalFlags, message.flags)
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_subject_cache") }
        }

        message.setCachedDecryptedSubject(protectedSubject)
        val persisted = loadDraft(messageId)
        val committedFlags = originalFlags + Flag.X_SUBJECT_DECRYPTED
        assertEquals(committedFlags, message.flags)
        assertEquals(committedFlags, persisted.flags)
        assertEquals(protectedSubject, persisted.subject)
        assertNoTransport()
    }

    @Test
    fun composerReceiptFailureRollsBackQueueAndSeparateEditorsCannotClaimPreparedDraft() {
        val draft = saveDraft("Source")
        val own = controller.prepareComposerSend(accountId, "action", "session", draft)
        assertThrows(app.smallthings.email.legacy.mailstore.ComposeSourceBusy::class.java) {
            controller.prepareComposerSend(accountId, "other", "other session", draft)
        }
        assertFalse(controller.queueComposerSend(accountId, own.id, "other session", mail("Wrong editor"), null))
        val before = count("messages")
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_receipt BEFORE UPDATE OF state ON compose_actions " +
                "WHEN NEW.state = 'queued' BEGIN SELECT RAISE(ABORT, 'injected failure'); END")
        }
        try {
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                controller.queueComposerSend(accountId, own.id, "session", mail("Outgoing"), null)
            }
            assertEquals(before, count("messages"))
            assertEquals(0L, count("outbox_state"))
            assertEquals(listOf(own), controller.composerRecovery(accountId, null))
            assertEquals("Source", loadDraft(draft).subject)
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_receipt") }
        }
        assertTrue(controller.retireComposerSend(accountId, own.id, "session"))
        assertFalse(controller.queueComposerSend(accountId, own.id, "session", mail("Late callback"), null))
        assertFalse(controller.queueComposerSend(accountId, "unknown", "session", mail("No preparation"), null))
        assertEquals(before, count("messages"))
        assertNoTransport()
    }

    @Test
    fun composerReceiptSurvivesNewControllerAndPhysicalOutboxDeletion() {
        // Stop the command consumer. These tests exercise local custody only.
        controller.stop()
        val action = controller.prepareComposerSend(accountId, "first action", "first editor", null)
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Identical content"), null))
        assertEquals(1L, count("outbox_state"))
        localStore.database.execute(true) { db ->
            db.execSQL("DELETE FROM messages WHERE id IN (SELECT queued_message_id FROM compose_actions)")
        }
        val restored = createController(notifications)
        restored.stop()
        assertEquals(action.id, restored.composerRecovery(accountId, null).single().id)
        assertTrue(restored.queueComposerSend(accountId, action.id, action.session, mail("Identical content"), null))
        assertEquals(0L, count("outbox_state"))
        assertTrue(restored.finishComposerSend(accountId, action.id))
        assertTrue(restored.releaseComposerReceipt(accountId, action.id))
        assertTrue(restored.composerRecovery(accountId, action.id).single().queued)
        assertTrue(restored.queueComposerSend(accountId, action.id, action.session, mail("Stale restored send"), null))
        assertEquals(0L, count("outbox_state"))
        val next = restored.prepareComposerSend(accountId, "second action", "first editor", null)
        assertTrue(restored.queueComposerSend(accountId, next.id, next.session, mail("Identical content"), null))
        assertEquals(1L, count("outbox_state"))
        assertEquals(2L, count("compose_actions"))
        assertNoTransport()
    }

    @Test
    fun reopenedLegacyDraftGetsOneSourceRevisionAndCleanupAfterHandoff() {
        controller.stop()
        val id = saveDraft("Legacy draft")
        val uid = kotlin.requireNotNull(store.getMessageServerId(id))
        val first = controller.loadDraftForEditing(accountId, draftsFolderId, uid)
        val revision = kotlin.requireNotNull(first.loadedDraftRevision)
        assertEquals(revision, controller.loadDraftForEditing(accountId, draftsFolderId, uid).loadedDraftRevision)
        assertNull(controller.loadMessage(accountId, draftsFolderId, uid).loadedDraftRevision)
        assertEquals(1L, count("compose_draft_revision"))

        val action = controller.prepareComposerSend(accountId, "reopen", "session", id, revision)
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Outgoing"), null))
        assertTrue(controller.finishComposerSend(accountId, action.id))
        assertEquals(0, store.getMessageCount(draftsFolderId))
        assertEquals(1L, count("outbox_state"))
        assertNoTransport()
    }

    @Test
    fun editAfterReopeningInvalidatesLoadedDraftCleanupAuthority() {
        controller.stop()
        val id = saveDraft("Previously downloaded")
        val uid = kotlin.requireNotNull(store.getMessageServerId(id))
        val revision = kotlin.requireNotNull(controller.loadDraftForEditing(accountId, draftsFolderId, uid).loadedDraftRevision)
        assertEquals(id, saveDraft("Replacement revision", id))
        val action = controller.prepareComposerSend(accountId, "previous-editor", "session", id, revision)
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Original edit"), null))
        assertTrue(controller.finishComposerSend(accountId, action.id))
        assertEquals("Replacement revision", loadDraft(id).subject)
        assertNoTransport()
    }

    @Test
    fun changingMimeBytesInPlaceAfterReopenPreservesTheUpdatedDraft() {
        controller.stop()
        val id = saveDraft("Edited in place")
        val uid = kotlin.requireNotNull(store.getMessageServerId(id))
        val original = controller.loadDraftForEditing(accountId, draftsFolderId, uid)
        val revision = kotlin.requireNotNull(original.loadedDraftRevision)
        val action = controller.prepareComposerSend(accountId, "old-content", "editor", id, revision)
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Outgoing"), null))
        localStore.database.execute(true) { db ->
            val replacement = android.content.ContentValues().apply {
                put("data", "Changed MIME bytes".toByteArray())
            }
            assertEquals(1, db.update("message_parts", replacement, "id = ?", arrayOf(original.messagePartId.toString())))
        }
        assertTrue(controller.finishComposerSend(accountId, action.id))
        val updated = controller.loadDraftForEditing(accountId, draftsFolderId, uid)
        assertEquals(original.messagePartId, updated.messagePartId)
        assertNotEquals(revision, kotlin.requireNotNull(updated.loadedDraftRevision))
        assertEquals("Changed MIME bytes", updated.body.inputStream.bufferedReader().use { it.readText() })
        assertNoTransport()
    }

    @Test
    fun partialOrWrongFolderCannotGrantDraftCleanupAuthority() {
        controller.stop()
        val id = saveDraft("Unfinished")
        val uid = kotlin.requireNotNull(store.getMessageServerId(id))
        account = account.copy(draftsFolderId = null)
        assertNull(controller.loadDraftForEditing(accountId, draftsFolderId, uid).loadedDraftRevision)
        account = account.copy(draftsFolderId = draftsFolderId)
        loadDraft(id).setFlag(Flag.X_DOWNLOADED_FULL, false)
        assertNull(controller.loadDraftForEditing(accountId, draftsFolderId, uid).loadedDraftRevision)
        assertEquals(0L, count("compose_draft_revision"))
        assertNoTransport()
    }

    @Test
    fun acknowledgedSendPreservesRevisionEditedBeforeCleanup() {
        controller.stop()
        val draftId = kotlin.requireNotNull(controller.saveComposerDraft(accountId, mail("Original"), null, null, "revision"))
        val prepared = controller.prepareComposerSend(accountId, "action", "session", draftId, "revision")
        assertTrue(controller.queueComposerSend(accountId, prepared.id, prepared.session, mail("Original"), null))
        assertEquals(draftId, controller.saveComposerDraft(accountId, mail("New revision"), draftId, null, "replacement"))
        assertTrue(controller.finishComposerSend(accountId, prepared.id))
        assertEquals("New revision", loadDraft(draftId).subject)
        assertNoTransport()
    }

    @Test
    fun pendingReplacementWithBoundServerUidPreservesDraftAndCleanupDebt() {
        controller.stop()
        val predecessor = remoteDraft(draftsFolderId, "Previous draft", "41")
        val source = draftMessage("Source")
        val draft = kotlin.requireNotNull(controller.saveComposerDraft(accountId, source, null, null, "source generation"))
        val uploadUid = kotlin.requireNotNull(store.getMessageServerId(draft))
        val action = controller.prepareComposerSend(accountId, "send", "editor", draft, "source generation")
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Outgoing"), null))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET uid = ? WHERE id = ?", arrayOf<Any>("acknowledged-server-uid", draft))
        }
        localStore.addPendingCommand(PendingReplace.create(
            draftsFolderId, draft, predecessor, uploadUid, source.messageId, loadDraft(predecessor).messageId,
        ))
        assertFalse(controller.finishComposerSend(accountId, action.id))
        assertEquals("Source", loadDraft(draft).subject)
        assertEquals("queued", controller.composerRecovery(accountId, action.id).single().state)
        assertFalse(controller.releaseComposerReceipt(accountId, action.id))
        assertNoTransport()
    }

    @Test
    fun rollbackOfOuterTransactionAlsoRollsBackReceiptAndQueue() {
        controller.stop()
        val action = controller.prepareComposerSend(accountId, "action", "editor", null)
        assertThrows(IllegalStateException::class.java) {
            controller.runLocalMessageTransaction(accountId) {
                check(controller.queueComposerSend(accountId, action.id, action.session, mail("Rollback"), null))
                error("Injected crash before outer commit")
            }
        }
        assertEquals(0L, count("outbox_state"))
        assertEquals(listOf(action), controller.composerRecovery(accountId, null))
        assertNoTransport()
    }

    @Test
    fun failedOutboxStateInsertRollsBackMessageAndPreservesDraft() {
        val draftId = saveDraft("Source")
        val beforeMessages = count("messages")
        val beforeFolders = count("folders")
        val beforeStates = count("outbox_state")
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_test_outbox_insert BEFORE INSERT ON outbox_state " +
                "BEGIN SELECT RAISE(FAIL, 'synthetic outbox state failure'); END")
        }
        try {
            try {
                controller.runLocalMessageTransaction(accountId) {
                    controller.queueMessageForSending(accountId, mail("Outgoing"), "Outgoing")
                }
                fail("A queue with no durable delivery state must not be acknowledged")
            } catch (_: android.database.sqlite.SQLiteException) {
                // insertOrThrow must propagate out of BOTH nested database callbacks.
            }
            assertEquals(beforeMessages, count("messages"))
            assertEquals(beforeFolders, count("folders"))
            assertEquals(beforeStates, count("outbox_state"))
            assertEquals("Source", loadDraft(draftId).subject)
            assertNoTransport()
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_test_outbox_insert") }
        }
    }

    @Test
    fun outerFailureRollsBackNativeDraftAndOutboxWritesTogether() {
        val draftId = saveDraft("Before")
        val beforeMessages = count("messages")
        val beforeStates = count("outbox_state")
        try {
            controller.runLocalMessageTransaction(accountId) {
                saveDraft("Uncommitted", draftId)
                controller.queueMessageForSending(accountId, mail("Uncommitted outgoing"), "Uncommitted outgoing")
                throw RejectSyntheticCommit()
            }
            fail("Expected rollback")
        } catch (_: RejectSyntheticCommit) {
            // The real native save and queue methods must join the SAME SQLite transaction.
        }
        assertEquals("Before", loadDraft(draftId).subject)
        assertEquals(beforeMessages, count("messages"))
        assertEquals(beforeStates, count("outbox_state"))
        assertNoTransport()
    }

    @Test
    fun returningFromTransactionMeansAnotherThreadCanReadCommittedOutbox() {
        val queuedId = controller.runLocalMessageTransaction(accountId) {
            controller.queueMessageForSending(accountId, mail("Committed"), "Committed")
        }
        val result = workers.submit<Pair<String?, SendState>> {
            messageSubject(queuedId) to localStore.outboxStateRepository.getOutboxState(queuedId).sendState
        }.get(10, TimeUnit.SECONDS)
        assertEquals("Committed" to SendState.READY, result)
        assertNoTransport()
    }

    private fun stagedRowHidden(row: UiDeleteRow): Boolean = MessageListCache.getCache(row.reference.accountId)
        .isHiddenInList(row.databaseId, row.reference.folderId, row.reference.uid, row.uidValidity)

    private fun deleteRow(folder: Long, id: Long): UiDeleteRow =
        checkNotNull(localStore.getFolder(folder).getMessage(id)).let { UiDeleteRow(it.makeMessageReference(), id, it.uidValidity) }

    @Test
    fun undoReleasesTheProjectionWithoutWritingEvenForPermanentDeletes() {
        val id = saveDraft("Undo permanent deletion")
        whenever(deleteDecider.isDeleteImmediately(accountId, draftsFolderId)).thenReturn(true)
        val row = deleteRow(draftsFolderId, id)
        val message = checkNotNull(localStore.getFolder(draftsFolderId).getMessage(id))
        val pending = localStore.pendingCommands.size
        val ticket = controller.prepareUiDeletion(listOf(row), threaded = false)
        try {
            assertFalse(controller.isMessageSuppressed(message))
            ticket.publish()
            assertThat(controller.isMessageSuppressed(message)).isFalse()
            assertThat(stagedRowHidden(row)).isTrue()
            assertEquals(row, deleteRow(draftsFolderId, id))
            assertEquals(pending, localStore.pendingCommands.size)
            ticket.undo()
            ticket.submit { error("Undo already settled the ticket") }
            awaitConsumerReplay()
            assertFalse(controller.isMessageSuppressed(message))
            assertThat(stagedRowHidden(row)).isFalse()
            assertEquals(row, deleteRow(draftsFolderId, id))
            assertEquals(pending, localStore.pendingCommands.size)
            assertNoTransport()
        } finally {
            ticket.undo()
        }
    }

    @Test
    fun mailboxRebuildCannotRetargetAListSelectionOrAnAlreadyStagedReaderDeletion() {
        val folder = remoteDrafts()
        val trash = localStore.createLocalFolder("Epoch Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        store.setFolderExtraNumber(folder, "imapUidValidity", 11L)
        val original = remoteDraft(folder, "First incarnation", "1")
        val listRow = store.getMessages("messages.id = ?", arrayOf(original.toString()), "messages.id") {
            UiDeleteRow(MessageReference(accountId, it.folderId, it.messageServerId), it.id, it.uidValidity)
        }.single()
        val loaded = deleteRow(folder, original)
        assertThat(listRow).isEqualTo(loaded)
        assertThat(loaded.uidValidity).isEqualTo(11L)
        val ticket = controller.prepareUiDeletion(listOf(loaded), false).also { it.publish() }
        try {
            store.destroyMessages(folder, listOf("1"))
            store.setFolderExtraNumber(folder, "imapUidValidity", 12L)
            assertThat(remoteDraft(folder, "Second incarnation", "1")).isEqualTo(original)
            val replacement = deleteRow(folder, original)
            assertThat(stagedRowHidden(replacement)).isFalse()
            assertThat(runCatching { controller.prepareUiDeletion(listOf(listRow), false).undo() }.exceptionOrNull()
                is IllegalStateException).isTrue()
            val failed = CompletableFuture<Int>()
            ticket.submit { failed.complete(it) }
            assertThat(failed.get(10, TimeUnit.SECONDS)).isEqualTo(1)
            assertThat(messageSubject(original)).isEqualTo("Second incarnation")
            assertThat(store.getMessageCount(trash)).isEqualTo(0)
            assertThat(localStore.pendingCommands.isEmpty()).isTrue()
            assertNoTransport()
        } finally { ticket.undo() }
    }

    @Test
    fun retiredThreadParentRemainsAPlaceholderAtPrepareAndCommit() {
        val folder = remoteDrafts()
        val trash = localStore.createLocalFolder("Parent Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val parentId = remoteDraft(folder, "parent", "18")
        val child = mail("Child").apply {
            setMessageId("<child@example.test>")
            setHeader("References", draftIdentity("parent"))
        }
        store.saveRemoteMessage(folder, "19", saveData.createSaveMessageData(child, MessageDownloadState.FULL))
        val parent = deleteRow(folder, parentId)
        val ticket = controller.prepareUiDeletion(listOf(parent), false).also { it.publish() }
        try {
            store.destroyMessages(folder, listOf("18"))
            val source = localStore.getFolder(folder)
            assertThat(source.getMessage(parentId)?.uid).isEqualTo("18")
            assertThat(source.getLiveMessage(parentId) == null).isTrue()
            assertThat(runCatching { controller.prepareUiDeletion(listOf(parent), false).undo() }.exceptionOrNull()
                is IllegalStateException).isTrue()
            val failed = CompletableFuture<Int>()
            ticket.submit { failed.complete(it) }
            assertThat(failed.get(10, TimeUnit.SECONDS)).isEqualTo(1)
            assertThat(source.getMessage("19")?.subject).isEqualTo("Child")
            assertThat(source.getMessage(parentId)?.uid).isEqualTo("18")
            assertThat(store.getMessageCount(trash)).isEqualTo(0)
            assertThat(localStore.pendingCommands.isEmpty()).isTrue()
            assertNoTransport()
        } finally { ticket.undo() }
    }

    @Test
    fun listOnlyUndoRetainsNotificationOnFlagRefreshAndShowsReplacementUid() {
        val folder = remoteDrafts()
        val id = remoteDraft(folder, "Unread source", "41")
        val row = deleteRow(folder, id)
        whenever(notificationStrategy.shouldNotifyForMessage(eq(accountId), any(), any(), eq(false))).thenReturn(true)
        val listener = mock<MessagingListener>()
        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        try {
            store.setMessageFlag(folder, "41", Flag.FLAGGED, true)
            val sync = controller.ControllerSyncListener(accountId, listener, false, NotificationState())
            sync.syncFlagChanged(DRAFT_SERVER_FOLDER, "41")
            verify(notifications, never()).removeNewMailNotification(accountId, row.reference)
            verify(listener, never()).synchronizeMailboxRemovedMessage(accountId, DRAFT_SERVER_FOLDER, "41")
            assertThat(stagedRowHidden(row)).isTrue()
            store.destroyMessages(folder, listOf("41"))
            assertThat(remoteDraft(folder, "Other unread message", "42")).isEqualTo(id)
            assertThat(stagedRowHidden(deleteRow(folder, id))).isFalse()
        } finally { ticket.undo() }
        assertThat(messageSubject(id)).isEqualTo("Other unread message")
        assertNoTransport()
    }

    @Test
    fun trimmingACachedBodyPreservesTheSelectedMessageIdentity() {
        val folder = store.createFolders(listOf(CreateFolderInfo(serverId = "undo-cache", name = "Undo Inbox",
            type = FolderType.REGULAR, settings = FolderSettings(25, true, false, false, false, false)))).single()
        val trash = localStore.createLocalFolder("Cached Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash, deletePolicy = DeletePolicy.NEVER)
        store.setFolderExtraNumber(folder, "imapUidValidity", 51L)
        store.saveRemoteMessage(folder, "55", saveData.createSaveMessageData(mail("Cached text"), MessageDownloadState.FULL))
        val message = checkNotNull(localStore.getFolder(folder).getMessage("55"))
        val row = deleteRow(folder, message.databaseId)
        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        val owner = app.smallthings.email.legacy.storage.messages.ManagedMailParts(localStore.database,
            storageFiles.createStorageFilesProvider(accountId)) { account }
        try {
            val part = owner.item(owner.batch(0, 100).single { it.id == message.messagePartId })
            assertThat(owner.remove(app.smallthings.email.legacy.ui.settings.general.StorageCategory.OFFLINE_MESSAGES,
                part.id) { true }).isTrue()
            assertThat(stagedRowHidden(deleteRow(folder, message.databaseId))).isTrue()
            val failed = CompletableFuture<Int>()
            ticket.submit { failed.complete(it) }
            assertThat(failed.get(10, TimeUnit.SECONDS)).isEqualTo(0)
            assertThat(store.getMessageCount(trash)).isEqualTo(1)
            assertNoTransport()
        } finally { ticket.undo() }
    }

    @Test
    fun failedVisibilityPublicationRestoresAllThreeFoldersAndTheOutboxReservation() {
        val first = deleteRow(draftsFolderId, saveDraft("First folder"))
        val other = localStore.createLocalFolder("Other synthetic", FolderType.REGULAR)
        val sample = mail("Second folder")
        val secondId = store.saveLocalMessage(other, saveData.createSaveMessageData(sample, MessageDownloadState.FULL), null)
        val second = deleteRow(other, secondId)
        val queued = controller.queueMessageForSending(accountId, mail("Third folder"), null)
        val outbox = outboxManager.getOutboxFolderIdSync(accountId, false)
        val third = deleteRow(outbox, queued)
        val rows = listOf(first, second, third)
        val ticket = controller.prepareUiDeletion(rows, false)
        var notifications = 0
        val listener = MessageListChangedListener {
            notifications++
            if (notifications >= 3) throw IllegalStateException("Synthetic change listener")
        }
        messageLists.addListener(accountId, listener)
        try {
            assertTrue(runCatching { ticket.publish() }.exceptionOrNull() is IllegalStateException)
            assertTrue(notifications >= 6)
            for (row in rows) {
                val message = checkNotNull(localStore.getFolder(row.reference.folderId).getMessage(row.databaseId))
                assertThat(stagedRowHidden(row)).isFalse()
                assertFalse(controller.isMessageSuppressed(message))
                assertEquals(row.reference, message.makeMessageReference())
            }
        } finally {
            messageLists.removeListener(listener)
            ticket.undo()
        }
        controller.prepareUiDeletion(listOf(third), false).undo()
        assertNoTransport()
    }

    @Test
    fun timeoutMovesExactRowOnceAndSkipsReplacementWithSameUid() {
        val trash = localStore.createLocalFolder("Undo Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val selected = deleteRow(draftsFolderId, saveDraft("Moves once"))
        val stale = deleteRow(draftsFolderId, saveDraft("Changed row"))
        val ticket = controller.prepareUiDeletion(listOf(selected, stale), threaded = false).also { it.publish() }
        try {
            val replacement = saveDraft("Replacement")
            localStore.database.execute(true) { db ->
                db.execSQL("UPDATE messages SET uid = ? WHERE id = ?", arrayOf<Any>("changed", stale.databaseId))
                db.execSQL("UPDATE messages SET uid = ? WHERE id = ?", arrayOf<Any>(stale.reference.uid, replacement))
            }
            val failed = java.util.concurrent.atomic.AtomicInteger(-1)
            ticket.submit(failed::set)
            ticket.submit { error("Repeated timeout committed twice") }
            ticket.undo()
            awaitConsumerReplay()
            assertEquals(1, failed.get())
            val live = store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId to it.subject }
            assertEquals(setOf(trash to "Moves once", draftsFolderId to "Changed row", draftsFolderId to "Replacement"), live.toSet())
            assertNoTransport()
        } finally { ticket.undo() }
    }

    @Test
    fun policyChangeRollsBackOneAccountAndIndependentAccountStillCompletes() {
        val primaryTrash = localStore.createLocalFolder("Original Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = primaryTrash)
        val first = deleteRow(draftsFolderId, saveDraft("Keep primary"))
        val other = AccountIdFactory.create()
        val otherAccount = FakeLegacyAccount.create(id = other).copy(isFinishedSetup = true)
        whenever(accounts.findById(other)).thenReturn(otherAccount)
        whenever(backends.getBackend(other)).thenReturn(backend)
        val otherLocal = localStores.getInstance(other)
        val otherFolder = otherLocal.createLocalFolder("Secondary Trash", FolderType.TRASH)
        val secondary = mail("Delete secondary")
        val otherId = stores.getMessageStore(other).saveLocalMessage(otherFolder,
            saveData.createSaveMessageData(secondary, MessageDownloadState.FULL, secondary.subject), null)
        val second = UiDeleteRow(checkNotNull(otherLocal.getFolder(otherFolder).getMessage(otherId)).makeMessageReference(), otherId, 0L)
        whenever(deleteDecider.isDeleteImmediately(other, otherFolder)).thenReturn(true)
        val ticket = controller.prepareUiDeletion(listOf(first, second), threaded = false).also { it.publish() }
        try {
            whenever(deleteDecider.isDeleteImmediately(accountId, draftsFolderId)).thenReturn(true)
            val failed = java.util.concurrent.atomic.AtomicInteger(-1)
            ticket.submit(failed::set)
            awaitConsumerReplay()
            assertEquals(1, failed.get())
            assertEquals(first, deleteRow(draftsFolderId, first.databaseId))
            assertNull(otherLocal.getFolder(otherFolder).getMessage(otherId))
            assertNoTransport()
        } finally { ticket.undo() }
    }

    private fun undoAndWaitForOutbox(ticket: UiMessageDeletion, failures: Int = 0) {
        val restored = CompletableFuture<Int>()
        ticket.undo { restored.complete(it) }
        assertThat(restored.get(10, TimeUnit.SECONDS)).isEqualTo(failures)
        awaitConsumerReplay()
    }

    @Test
    fun abandoningOutboxUndoKeepsQueuedMailPausedAcrossReopenAndRecoverableAsADraft() {
        account = account.copy(isUploadSentMessages = false)
        val id = controller.queueMessageForSending(accountId, mail("Held until reviewed"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(folder, id)
        val previous = localStore.outboxStateRepository.getOutboxState(id)
        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        try {
            controller.sendPendingMessagesSynchronous(accountId)
            // Bypass all process-local reservations and read the same committed database on an independent handle.
            // No cancel, stop or Undo callback has run. A cold sender still cannot claim the row.
            LocalStoreProvider().withUnpublishedStore(accountId) { reopened ->
                val repository = reopened.outboxStateRepository
                assertThat(repository.getOutboxState(id)).isEqualTo(previous.copy(sendState = SendState.PAUSED_FOR_DELETE))
                assertThat(repository.claimSubmission(id, folder, row.reference.uid) == null).isTrue()
                assertThat(repository.getSubmission(id) == null).isTrue()
            }
            ticket.abandon()
            ticket.undo { error("An abandoned selection cannot restore delivery") }
            assertThat(stagedRowHidden(row)).isFalse()
            controller.stop()
            controller = createController(notifications)
            controller.sendPendingMessagesSynchronous(accountId)
            assertThat(controller.getOutboxDeliveryStatus(row.reference)).isEqualTo(OutboxDeliveryStatus.PAUSED_FOR_DELETE)
            assertThat(messageSubject(id)).isEqualTo("Held until reviewed")

            // Undoing a new deletion of this already-paused row cannot authorize delivery either.
            undoAndWaitForOutbox(controller.prepareUiDeletion(listOf(row), false))
            controller.sendPendingMessagesSynchronous(accountId)
            val moved = CompletableFuture<OutboxDraftMoveResult>()
            controller.moveToDraftsFolder(accountId, folder, listOf(row.reference), false) { moved.complete(it) }
            assertThat(moved.get(10, TimeUnit.SECONDS)).isEqualTo(OutboxDraftMoveResult.MOVED)
            assertThat(store.getMessageCount(draftsFolderId)).isEqualTo(1)
            assertThat(store.getMessageCount(folder)).isEqualTo(0)
            assertNoTransport()
        } finally { ticket.abandon() }
    }

    @Test
    fun failedOutboxDeleteStaysPausedUntilReviewedAndSuccessfulDeleteNeverTransmits() {
        val id = controller.queueMessageForSending(accountId, mail("Retry local deletion"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(folder, id)
        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        controller.sendPendingMessagesSynchronous(accountId)
        whenever(deleteDecider.isDeleteImmediately(accountId, folder)).thenReturn(true)
        val failed = CompletableFuture<Int>()
        ticket.submit { failed.complete(it) }
        assertThat(failed.get(10, TimeUnit.SECONDS)).isEqualTo(1)
        controller.sendPendingMessagesSynchronous(accountId)
        assertThat(controller.getOutboxDeliveryStatus(row.reference)).isEqualTo(OutboxDeliveryStatus.PAUSED_FOR_DELETE)
        val removed = CompletableFuture<Int>()
        controller.prepareUiDeletion(listOf(row), false).submit { removed.complete(it) }
        assertThat(removed.get(10, TimeUnit.SECONDS)).isEqualTo(0)
        controller.sendPendingMessagesSynchronous(accountId)
        assertThat(localStore.getFolder(folder).getMessage(id) == null).isTrue()
        assertNoTransport()
    }

    @Test
    fun explicitUndoAllowsOnlyLocalFilingForAMissedAcceptedReceipt() {
        val sent = localStore.createLocalFolder("Held accepted Sent", FolderType.SENT)
        account = account.copy(sentFolderId = sent, isUploadSentMessages = true)
        val id = controller.queueMessageForSending(accountId, mail("Accepted before Delete"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(folder, id)
        val repository = localStore.outboxStateRepository
        val claim = checkNotNull(repository.claimSubmission(id, folder, row.reference.uid))
        repository.markAccepted(id, claim.attemptId)
        val ticket = controller.prepareUiDeletion(listOf(row), false)
        try {
            controller.sendPendingMessagesSynchronous(accountId)
            assertThat(repository.getSubmission(id)?.disposition).isEqualTo(OutboxSubmission.Disposition.ACCEPTED)
            undoAndWaitForOutbox(ticket)
            assertThat(store.getMessageCount(sent)).isEqualTo(1)
            assertThat(repository.getSubmission(id) == null).isTrue()
            assertNoTransport()
        } finally { ticket.abandon() }
    }

    @Test
    fun explicitUndoPreservesPreviousErrorAndUnconfirmedSubmissionStates() {
        val errorId = controller.queueMessageForSending(accountId, mail("Already failed"), null)
        val uncertainId = controller.queueMessageForSending(accountId, mail("Already claimed"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val rows = listOf(deleteRow(folder, errorId), deleteRow(folder, uncertainId))
        val repository = localStore.outboxStateRepository
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE outbox_state SET send_state='error',error='Previous error' WHERE message_id=?", arrayOf(errorId))
        }
        val error = repository.getOutboxState(errorId)
        val uncertain = checkNotNull(repository.claimSubmission(uncertainId, folder, rows.last().reference.uid))
        undoAndWaitForOutbox(controller.prepareUiDeletion(rows, false))
        assertThat(repository.getOutboxState(errorId)).isEqualTo(error)
        assertThat(repository.getSubmission(uncertainId)).isEqualTo(uncertain)
        assertThat(repository.getOutboxState(uncertainId).sendState).isEqualTo(SendState.ERROR)
        assertNoTransport()
    }

    @Test
    fun undoOutboxResumesOnlyThePreviouslyBlockedRowAndDoesNotInitiateANewSend() {
        account = account.copy(isUploadSentMessages = false)
        val first = controller.queueMessageForSending(accountId, mail("Missed pass"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(folder, first)
        undoAndWaitForOutbox(controller.prepareUiDeletion(listOf(row), false))
        verify(backend, never()).sendMessage(any())

        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        try {
            controller.sendPendingMessagesSynchronous(accountId)
            verify(backend, never()).sendMessage(any())
            val later = controller.queueMessageForSending(accountId, mail("No send requested"), null)
            undoAndWaitForOutbox(ticket)
            verify(backend, times(1)).sendMessage(any())
            assertNull(localStore.getFolder(folder).getMessage(first))
            assertEquals("No send requested", messageSubject(later))
        } finally { ticket.undo() }
    }

    @Test
    fun aMultiAccountPreparationRechecksTheOutboxReservationAfterEnumeration() {
        val first = controller.queueMessageForSending(accountId, mail("Completed elsewhere"), null)
        val outbox = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(outbox, first)
        val other = AccountIdFactory.create()
        val otherAccount = FakeLegacyAccount.create(id = other).copy(isFinishedSetup = true)
        whenever(accounts.findById(other)).thenReturn(otherAccount)
        val otherLocal = localStores.getInstance(other)
        val otherFolder = otherLocal.createLocalFolder("Other account selection", FolderType.REGULAR)
        val otherId = stores.getMessageStore(other).saveLocalMessage(otherFolder,
            saveData.createSaveMessageData(mail("Other account"), MessageDownloadState.FULL), null)
        val otherMessage = checkNotNull(otherLocal.getFolder(otherFolder).getMessage(otherId))
        val second = UiDeleteRow(otherMessage.makeMessageReference(), otherId, otherMessage.uidValidity)
        val once = AtomicBoolean()
        whenever(accounts.findById(other)).thenAnswer {
            if (once.compareAndSet(false, true)) {
                store.destroyMessages(outbox, listOf(row.reference.uid))
                assertThat(controller.queueMessageForSending(accountId, mail("Reused id"), null)).isEqualTo(first)
            }
            otherAccount
        }
        assertThat(runCatching { controller.prepareUiDeletion(listOf(row, second), false).undo() }.exceptionOrNull()
            is IllegalStateException).isTrue()
        assertThat(messageSubject(first)).isEqualTo("Reused id")
        controller.prepareUiDeletion(listOf(deleteRow(outbox, first)), false).undo()
        assertNoTransport()
    }

    @Test
    fun deferredDeliveryKeepsTheActualScannedUidWhenAnOutboxIdIsReused() {
        account = account.copy(isUploadSentMessages = false)
        val id = controller.queueMessageForSending(accountId, mail("Retired queue entry"), null)
        val outbox = outboxManager.getOutboxFolderIdSync(accountId, false)
        val row = deleteRow(outbox, id)
        val ticket = controller.prepareUiDeletion(listOf(row), false).also { it.publish() }
        try {
            store.destroyMessages(outbox, listOf(row.reference.uid))
            assertThat(controller.queueMessageForSending(accountId, mail("Scanned replacement"), null)).isEqualTo(id)
            controller.sendPendingMessagesSynchronous(accountId)
            verify(backend, never()).sendMessage(any())
            val later = controller.queueMessageForSending(accountId, mail("After scan"), null)
            undoAndWaitForOutbox(ticket, failures = 1)
            verify(backend).sendMessage(argThat { subject == "Scanned replacement" })
            assertThat(messageSubject(later)).isEqualTo("After scan")
        } finally { ticket.undo() }
    }

    @Test
    fun coldOutboxCacheDoesNotDeadlockTrashInsideLocalTransaction() {
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val draft = saveDraft("Move to Trash")
        val uid = kotlin.requireNotNull(store.getMessageServerId(draft))

        boundedTransaction {
            controller.applyLocalMessageAction(accountId, draftsFolderId, uid,
                MessagingController.LocalMessageAction.TRASH, trash)
        }

        val active = store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId }
        assertEquals(listOf(trash), active)
        assertEquals(0L, count("outbox_state"))
        runBlocking { verify(outboxManager, never()).getOutboxFolderId(any(), any()) }
        assertNoTransport()
    }

    @Test
    fun coldOutboxCacheDoesNotDeadlockPermanentDeleteInsideLocalTransaction() {
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val message = mail("Delete synthetic")
        val sourceId = store.saveLocalMessage(trash,
            saveData.createSaveMessageData(message, MessageDownloadState.FULL, message.subject), null)
        val uid = kotlin.requireNotNull(store.getMessageServerId(sourceId))

        boundedTransaction {
            controller.applyLocalMessageAction(accountId, trash, uid,
                MessagingController.LocalMessageAction.PERMANENT_DELETE, null)
        }

        assertTrue(store.getMessages("1 = 1", emptyArray(), "messages.id") { it.id }.isEmpty())
        assertEquals(0L, count("outbox_state"))
        runBlocking { verify(outboxManager, never()).getOutboxFolderId(any(), any()) }
        assertNoTransport()
    }

    @Test
    fun localUidMoveAndArchiveRejectRatherThanAcknowledgeSkippedMove() {
        val inbox = localStore.createLocalFolder("Synthetic Inbox", FolderType.INBOX)
        val destination = localStore.createLocalFolder("Synthetic Destination", FolderType.INBOX)
        val archive = localStore.createLocalFolder("Synthetic Archive", FolderType.ARCHIVE)
        account = account.copy(archiveFolderId = archive)
        whenever(backend.supportsMove).thenReturn(true)
        val message = mail("Unsynced")
        val sourceId = store.saveLocalMessage(inbox,
            saveData.createSaveMessageData(message, MessageDownloadState.FULL, message.subject), null)
        val uid = kotlin.requireNotNull(store.getMessageServerId(sourceId))
        assertTrue(uid.startsWith(FakeLocalMessageUidPrefixProvider().get()))
        for ((action, target) in listOf(
            MessagingController.LocalMessageAction.MOVE to destination,
            MessagingController.LocalMessageAction.ARCHIVE to archive,
        )) {
            try {
                controller.runLocalMessageTransaction(accountId) {
                    controller.applyLocalMessageAction(accountId, inbox, uid, action, target)
                }
                fail("Local-only UID must not be acknowledged as moved")
            } catch (exception: IllegalStateException) {
                assertEquals(if (action == MessagingController.LocalMessageAction.MOVE)
                    "Message cannot be moved" else "Message cannot be archived", exception.message)
            }
        }
        assertEquals(listOf(inbox),
            store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId })
        assertNoTransport()
    }

    @Test
    fun threadExpansionPreservesRootOrderAcrossWindows() {
        val (_, _, rows) = seedReadStarredTransfer("42", "17")
        fun root(index: Int) = rows[index].let { if (it.rootId == -1L) it.threadId else it.rootId }
        val ids = LongArray(66) { -1L }.apply { this[0] = root(1); this[1] = root(0); this[64] = root(1) }
        val found = localStore.getMessagesInThreads(ids, ids.size)
        assertEquals(listOf("17", "42", "17"), found.map { it.uid })
        assertThat(found[0] !== found[2]).isTrue()
        assertNoTransport()
    }

    @Test
    fun transferEnvelopeBatchesPreserveOrderAndSkipMissingRows() {
        val fixture = seedReadStarredTransfer("42", "17")
        val folder = localStore.getFolder(fixture.inbox)
        val ids = List(70) { when (it % 3) { 0 -> "17"; 1 -> "missing"; else -> "42" } }
        val found = folder.getMessagesByUids(ids)
        assertEquals(ids.filterNot { it == "missing" }, found.map { it.uid })
        assertThat(found[0] !== found[2]).isTrue()
        assertEquals(ids.filter { it == "missing" }, folder.extractNewMessages(ids))
        assertNoTransport()
    }

    @Test
    fun deletionBatchesKeepMissingSlotsAcrossBoundariesAndRestrictTheFolder() {
        val (source, other, rows) = seedReadStarredTransfer("42", "17")
        val keys = List(70) { when (it % 3) { 0 -> rows[1].databaseId; 1 -> -1L; else -> rows[0].databaseId } }
        val found = localStore.getFolder(source).getLiveMessageSlots(keys)
        assertEquals(keys.map { it.takeIf { id -> id > 0 } }, found.map { it?.databaseId })
        assertThat(found[0] !== found[3]).isTrue()
        assertThat(localStore.getFolder(other).getLiveMessageSlots(keys).all { it == null }).isTrue()
        assertNoTransport()
    }

    @Test
    fun readStarredMovePublishesCommittedCounts() = checkReadStarredTransfer(MessagingController.MoveOrCopyFlavor.MOVE)

    @Test
    fun readStarredCopyPublishesCommittedCounts() = checkReadStarredTransfer(MessagingController.MoveOrCopyFlavor.COPY)

    @Test
    fun readStarredMovePublishesCountsBeforeFailedBackendReplay() =
        checkReadStarredTransfer(MessagingController.MoveOrCopyFlavor.MOVE, failReplay = true)

    @Test
    fun readStarredCopyPublishesCountsBeforeFailedBackendReplay() =
        checkReadStarredTransfer(MessagingController.MoveOrCopyFlavor.COPY, failReplay = true)

    private fun checkReadStarredTransfer(operation: MessagingController.MoveOrCopyFlavor, failReplay: Boolean = false) {
        val inboxServer = "synthetic-transfer-inbox"
        val targetServer = "synthetic-transfer-target"
        val uid = "synthetic-read-starred"
        val remoteUid = "synthetic-transferred-uid"
        val fixture = seedReadStarredTransfer(uid)
        val (inbox, target, messages) = fixture
        val localMessage = messages.single()
        fun folderCounts() = transferFolderCounts(fixture)

        val isCopy = operation == MessagingController.MoveOrCopyFlavor.COPY
        val expected = mapOf(inbox to (0 to if (isCopy) 1 else 0), target to (0 to 1))
        val counts = DefaultMessageCountsProvider(accounts, stores, controller, outboxManager, TestLogger())
        assertEquals(mapOf(inbox to (0 to 1), target to (0 to 0)), folderCounts())
        assertEquals(1, counts.getMessageCounts(accountId).starred)
        whenever(backend.supportsMove).thenReturn(true)
        whenever(backend.supportsCopy).thenReturn(true)
        whenever(backend.moveMessages(inboxServer, targetServer, listOf(uid))).thenReturn(mapOf(uid to remoteUid))
        whenever(backend.copyMessages(inboxServer, targetServer, listOf(uid))).thenReturn(mapOf(uid to remoteUid))

        val transactionOwner = Thread.currentThread()
        val replayEntered = CountDownLatch(1)
        val allowReplay = CountDownLatch(1)
        whenever(backends.getBackend(accountId)).thenAnswer {
            if (Thread.currentThread() !== transactionOwner) {
                replayEntered.countDown()
                check(allowReplay.await(10, TimeUnit.SECONDS))
                if (failReplay) throw MessagingException("Synthetic backend unavailable during replay")
            }
            backend
        }
        val accountEvents = mutableListOf<Map<Long, Pair<Int, Int>>>()
        val folderEvents = mutableListOf<Pair<Long, Map<Long, Pair<Int, Int>>>>()
        val storeListener = MessageListChangedListener { accountEvents += folderCounts() }
        val folderListener = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                if (changedAccountId == accountId) folderEvents += folderId to folderCounts()
            }
        }
        messageLists.addListener(accountId, storeListener)
        controller.addListener(folderListener)
        try {
            controller.runLocalMessageTransaction(accountId) {
                controller.moveOrCopyMessageSynchronous(accountId, inbox, listOf(localMessage), target, operation)
                assertTrue(accountEvents.isEmpty())
                assertTrue(folderEvents.isEmpty())
            }
            check(replayEntered.await(10, TimeUnit.SECONDS))
            assertEquals(expected, folderCounts())
            assertEquals(listOf(expected), accountEvents)
            val affectedFolders = if (isCopy) listOf(target) else listOf(inbox, target)
            assertEquals(affectedFolders.map { it to expected }, folderEvents)
            assertEquals(if (isCopy) 2 else 1, counts.getMessageCounts(accountId).starred)

            allowReplay.countDown()
            val finished = CountDownLatch(1)
            controller.putBackground("synthetic transfer replay barrier", null) { finished.countDown() }
            check(finished.await(10, TimeUnit.SECONDS))
            assertEquals(expected, folderCounts())
            assertEquals(if (failReplay) 1 else 0, localStore.pendingCommands.size)
            if (failReplay) {
                verify(backend, never()).moveMessages(any(), any(), any())
                verify(backend, never()).copyMessages(any(), any(), any())
            } else if (isCopy) {
                verify(backend).copyMessages(inboxServer, targetServer, listOf(uid))
            } else {
                verify(backend).moveMessages(inboxServer, targetServer, listOf(uid))
            }
            assertNoTransport()
        } finally {
            allowReplay.countDown()
            controller.removeListener(folderListener)
            messageLists.removeListener(storeListener)
        }
    }

    @Test
    fun ordinaryReadStarredCopyPublishesCommittedPrefixAfterLocalFailure() =
        checkReadStarredTransferWriteFailure(MessagingController.MoveOrCopyFlavor.COPY)

    @Test
    fun ordinaryReadStarredMovePublishesCommittedPrefixAfterLocalFailure() =
        checkReadStarredTransferWriteFailure(MessagingController.MoveOrCopyFlavor.MOVE)

    @Test
    fun guardedReadStarredCopyPublishesNothingAfterLocalRollback() =
        checkReadStarredTransferWriteFailure(MessagingController.MoveOrCopyFlavor.COPY, guarded = true)

    private fun checkReadStarredTransferWriteFailure(
        operation: MessagingController.MoveOrCopyFlavor,
        guarded: Boolean = false,
    ) {
        val fixture = seedReadStarredTransfer("first-local-write", "second-local-write")
        val (inbox, target, messages) = fixture
        val isCopy = operation == MessagingController.MoveOrCopyFlavor.COPY
        whenever(backend.supportsMove).thenReturn(true)
        whenever(backend.supportsCopy).thenReturn(true)
        localStore.database.execute(true) { db ->
            val failurePoint = if (isCopy) {
                "BEFORE INSERT ON message_parts WHEN EXISTS(" +
                    "SELECT 1 FROM messages WHERE folder_id = $target AND empty = 0 AND deleted = 0)"
            } else {
                "BEFORE UPDATE OF deleted ON messages WHEN OLD.id = ${messages[1].databaseId} AND NEW.deleted = 1"
            }
            db.execSQL("CREATE TRIGGER fail_read_starred_transfer $failurePoint " +
                "BEGIN SELECT RAISE(ABORT, 'synthetic later row failure'); END")
        }
        val accountEvents = mutableListOf<Map<Long, Pair<Int, Int>>>()
        val folderEvents = mutableListOf<Long>()
        val storeListener = MessageListChangedListener { accountEvents += transferFolderCounts(fixture) }
        val folderListener = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                if (changedAccountId == accountId) folderEvents += folderId
            }
        }
        messageLists.addListener(accountId, storeListener)
        controller.addListener(folderListener)
        try {
            val failure = runCatching {
                val transfer = { controller.moveOrCopyMessageSynchronous(accountId, inbox, messages, target, operation) }
                if (guarded) controller.runLocalMessageTransaction(accountId, transfer) else transfer()
            }.exceptionOrNull()
            assertTrue(failure is SQLiteException)
            assertTrue(failure?.message.orEmpty().contains("synthetic later row failure"))
            val expected = if (guarded) {
                mapOf(inbox to (0 to 2), target to (0 to 0))
            } else if (isCopy) {
                mapOf(inbox to (0 to 2), target to (0 to 1))
            } else {
                mapOf(inbox to (0 to 1), target to (0 to 1))
            }
            assertEquals(expected, transferFolderCounts(fixture))
            assertEquals(if (guarded) emptyList() else listOf(expected), accountEvents)
            assertEquals(if (guarded) emptyList() else if (isCopy) listOf(target) else listOf(inbox, target), folderEvents)
            assertTrue(localStore.pendingCommands.isEmpty())
            verify(backend, never()).moveMessages(any(), any(), any())
            verify(backend, never()).copyMessages(any(), any(), any())
            assertNoTransport()
        } finally {
            controller.removeListener(folderListener)
            messageLists.removeListener(storeListener)
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_read_starred_transfer") }
        }
    }

    @Test
    fun ordinaryReadStarredCopyKeepsDurableReplayDespiteThrowingObservers() {
        val fixture = seedReadStarredTransfer("observer-failure-uid")
        val (inbox, target, messages) = fixture
        whenever(backend.supportsCopy).thenReturn(true)
        val uid = messages.single().uid
        whenever(backend.copyMessages("synthetic-transfer-inbox", "synthetic-transfer-target", listOf(uid)))
            .thenReturn(mapOf(uid to "synthetic-replayed-copy"))
        var pendingAtAccountNotification = -1
        val throwingAccount = object : MessageListChangedListener {
            override fun onMessageListChanged() {
                pendingAtAccountNotification = localStore.pendingCommands.size
                messageLists.removeListener(this)
                throw IllegalStateException("synthetic account observer failure")
            }
        }
        val throwingFolder = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                throw IllegalStateException("synthetic folder observer failure")
            }
        }
        val observedFolders = mutableListOf<Long>()
        val folderListener = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                if (changedAccountId == accountId) observedFolders += folderId
            }
        }
        messageLists.addListener(accountId, throwingAccount)
        controller.addListener(throwingFolder)
        controller.addListener(folderListener)
        try {
            controller.moveOrCopyMessageSynchronous(accountId, inbox, messages, target, MessagingController.MoveOrCopyFlavor.COPY)
            assertEquals(1, pendingAtAccountNotification)
            assertEquals(listOf(target), observedFolders)
            val finished = CountDownLatch(1)
            controller.putBackground("synthetic observer failure barrier", null) { finished.countDown() }
            check(finished.await(10, TimeUnit.SECONDS))
            verify(backend).copyMessages("synthetic-transfer-inbox", "synthetic-transfer-target", listOf(uid))
            assertTrue(localStore.pendingCommands.isEmpty())
            assertEquals(mapOf(inbox to (0 to 1), target to (0 to 1)), transferFolderCounts(fixture))
            assertNoTransport()
        } finally {
            controller.removeListener(folderListener)
            controller.removeListener(throwingFolder)
            messageLists.removeListener(throwingAccount)
        }
    }

    @Test
    fun ordinaryReadStarredCopyPropagatesObserverCancellationAfterSchedulingReplay() =
        checkReadStarredObserverSignal(CancellationException("synthetic observer cancellation"))

    @Test
    fun ordinaryReadStarredCopyRestoresObserverInterruptAndSchedulesReplay() =
        checkReadStarredObserverSignal(InterruptedException("synthetic observer interrupt"))

    private fun checkReadStarredObserverSignal(signal: Exception) {
        val fixture = seedReadStarredTransfer("observer-signal-uid")
        val (inbox, target, messages) = fixture
        whenever(backend.supportsCopy).thenReturn(true)
        val uid = messages.single().uid
        whenever(backend.copyMessages("synthetic-transfer-inbox", "synthetic-transfer-target", listOf(uid)))
            .thenReturn(mapOf(uid to "synthetic-replayed-signal-copy"))
        val accountsListener = object : MessageListChangedListener {
            override fun onMessageListChanged() {
                messageLists.removeListener(this)
                throw signal
            }
        }
        val folders = mutableListOf<Long>()
        val folderListener = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                if (changedAccountId == accountId) folders += folderId
            }
        }
        messageLists.addListener(accountId, accountsListener)
        controller.addListener(folderListener)
        try {
            val failure = runCatching {
                controller.moveOrCopyMessageSynchronous(accountId, inbox, messages, target, MessagingController.MoveOrCopyFlavor.COPY)
            }.exceptionOrNull()
            val interrupted = Thread.interrupted()
            assertSame(signal, failure)
            assertEquals(signal is InterruptedException, interrupted)
            assertEquals(listOf(target), folders)
            val finished = CountDownLatch(1)
            controller.putBackground("synthetic observer signal replay barrier", null) { finished.countDown() }
            check(finished.await(10, TimeUnit.SECONDS))
            verify(backend).copyMessages("synthetic-transfer-inbox", "synthetic-transfer-target", listOf(uid))
            assertTrue(localStore.pendingCommands.isEmpty())
            assertNoTransport()
        } finally {
            if (signal is InterruptedException) Thread.interrupted()
            controller.removeListener(folderListener)
            messageLists.removeListener(accountsListener)
        }
    }

    @Test
    fun ordinaryReadStarredCopyKeepsOriginalQueueFailureAndPublishesLocalCommit() {
        val fixture = seedReadStarredTransfer("queue-failure-uid")
        val (inbox, target, messages) = fixture
        whenever(backend.supportsCopy).thenReturn(true)
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_transfer_enqueue BEFORE INSERT ON pending_commands " +
                "BEGIN SELECT RAISE(ABORT, 'synthetic transfer queue failure'); END")
        }
        val accountEvents = mutableListOf<Map<Long, Pair<Int, Int>>>()
        val observerCancellation = CancellationException("synthetic observer cancellation")
        val storeListener = MessageListChangedListener {
            accountEvents += transferFolderCounts(fixture)
            throw observerCancellation
        }
        messageLists.addListener(accountId, storeListener)
        try {
            val failure = runCatching {
                controller.moveOrCopyMessageSynchronous(accountId, inbox, messages, target, MessagingController.MoveOrCopyFlavor.COPY)
            }.exceptionOrNull()
            assertEquals("Unable to enqueue pending command", failure?.message)
            assertTrue(failure?.cause?.message.orEmpty().contains("synthetic transfer queue failure"))
            assertSame(observerCancellation, failure?.suppressed?.single())
            val expected = mapOf(inbox to (0 to 1), target to (0 to 1))
            assertEquals(expected, transferFolderCounts(fixture))
            assertEquals(listOf(expected), accountEvents)
            assertTrue(localStore.pendingCommands.isEmpty())
            verify(backend, never()).copyMessages(any(), any(), any())
            assertNoTransport()
        } finally {
            messageLists.removeListener(storeListener)
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_transfer_enqueue") }
        }
    }

    private data class ReadStarredTransferFixture(val inbox: Long, val target: Long, val messages: List<LocalMessage>)

    private fun seedReadStarredTransfer(vararg uids: String): ReadStarredTransferFixture {
        fun createFolder(serverId: String, type: FolderType) = store.createFolders(listOf(CreateFolderInfo(
            serverId = serverId, name = serverId, type = type,
            settings = FolderSettings(25, true, false, false, false, false),
        ))).single().also { store.setFolderExtraNumber(it, "imapUidValidity", 1L) }
        val inbox = createFolder("synthetic-transfer-inbox", FolderType.INBOX)
        val target = createFolder("synthetic-transfer-target", FolderType.REGULAR)
        account = account.copy(inboxFolderId = inbox)
        val messages = uids.map { serverId ->
            val message = mail("Read and starred").apply {
                uid = serverId
                setMessageId("<$serverId@example.test>")
                setFlag(Flag.SEEN, true)
                setFlag(Flag.FLAGGED, true)
            }
            store.saveRemoteMessage(inbox, serverId, saveData.createSaveMessageData(message, MessageDownloadState.FULL))
            checkNotNull(localStore.getFolder(inbox).getMessage(serverId))
        }
        return ReadStarredTransferFixture(inbox, target, messages)
    }

    private fun transferFolderCounts(fixture: ReadStarredTransferFixture): Map<Long, Pair<Int, Int>> =
        store.getDisplayFolders(includeHiddenFolders = false, outboxFolderId = null) {
            it.id to (it.unreadMessageCount to it.starredMessageCount)
        }.filter { it.first == fixture.inbox || it.first == fixture.target }.toMap()

    @Test
    fun trashCapabilityCannotUseImmediateDeletePolicyForSpam() {
        val spam = localStore.createLocalFolder("Synthetic Spam", FolderType.SPAM)
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(spamFolderId = spam, trashFolderId = trash)
        whenever(deleteDecider.isDeleteImmediately(accountId, spam)).thenReturn(true)
        val message = mail("Retain synthetic spam")
        val sourceId = store.saveLocalMessage(spam,
            saveData.createSaveMessageData(message, MessageDownloadState.FULL, message.subject), null)
        val uid = kotlin.requireNotNull(store.getMessageServerId(sourceId))
        val pendingBefore = count("pending_commands")
        try {
            controller.runLocalMessageTransaction(accountId) {
                controller.applyLocalMessageAction(accountId, spam, uid,
                    MessagingController.LocalMessageAction.TRASH, trash)
            }
            fail("TRASH capability must not permanently delete a Spam message")
        } catch (exception: IllegalStateException) {
            assertEquals("Message cannot be moved", exception.message)
        }
        verify(deleteDecider, never()).isDeleteImmediately(accountId, spam)
        assertEquals(listOf(spam),
            store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId })
        assertEquals(pendingBefore, count("pending_commands"))
        assertEquals("Retain synthetic spam", messageSubject(sourceId))
        assertNoTransport()
    }

    @Test
    fun failedSecondFlagBatchRollsBackTheFirstAndSuccessReturnsBoundEvidence() {
        val (source, _, rows) = seedReadStarredTransfer("42", "17")
        val ids = listOf(rows[0].databaseId) + List(499) { -1L } + rows[1].databaseId
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_second_flag_batch BEFORE UPDATE OF flagged ON messages " +
                "WHEN OLD.id = ${rows[1].databaseId} BEGIN SELECT RAISE(FAIL, 'synthetic flag failure'); END")
        }
        try {
            assertTrue(runCatching { localStore.setFlag(ids, Flag.FLAGGED, false) }.isFailure)
            assertTrue(checkNotNull(localStore.getFolder(source).getMessage("42")).isSet(Flag.FLAGGED))
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_second_flag_batch") }
        }
        val targets = localStore.setFlag(ids, Flag.FLAGGED, false).getValue(source)
        assertEquals(listOf("42", "17"), targets.uids)
        assertEquals(1L, targets.generation)
        assertNoTransport()
    }

    @Test
    fun queuedStarCountsPublishEvenWhenBackendResolutionFails() = checkQueuedStarCounts(backendSupportsFlags = null)

    @Test
    fun queuedStarCountsPublishWhenBackendSupportsFlags() = checkQueuedStarCounts(backendSupportsFlags = true)

    @Test
    fun queuedStarCountsPublishWhenBackendDoesNotSupportFlags() = checkQueuedStarCounts(backendSupportsFlags = false)

    private fun checkQueuedStarCounts(backendSupportsFlags: Boolean?) {
        val serverFolder = "synthetic-star-inbox"
        val uid = "synthetic-star-message"
        val inbox = store.createFolders(listOf(CreateFolderInfo(
            serverId = serverFolder, name = "Synthetic Inbox", type = FolderType.INBOX,
            settings = FolderSettings(25, true, false, false, false, false),
        ))).single()
        store.setFolderExtraNumber(inbox, "imapUidValidity", 1L)
        account = account.copy(inboxFolderId = inbox)
        val message = mail("Change local star").apply { this.uid = uid }
        store.saveRemoteMessage(inbox, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL))
        val messageId = checkNotNull(localStore.getFolder(inbox).getMessage(uid)).databaseId
        val accountCounts = DefaultMessageCountsProvider(accounts, stores, controller, outboxManager, TestLogger())
        fun starredCounts(): Pair<Int, Int> {
            val folderCount = store.getDisplayFolders(includeHiddenFolders = false, outboxFolderId = null) {
                it.id to it.starredMessageCount
            }.single { it.first == inbox }.second
            return folderCount to accountCounts.getMessageCounts(accountId).starred
        }
        fun awaitController() {
            val barrier = CountDownLatch(1)
            controller.putBackground("synthetic star publication barrier", null) { barrier.countDown() }
            check(barrier.await(10, TimeUnit.SECONDS))
        }

        if (backendSupportsFlags == null) {
            whenever(backends.getBackend(accountId)).thenThrow(IllegalStateException("Synthetic backend unavailable"))
        } else {
            whenever(backend.supportsFlags).thenReturn(backendSupportsFlags)
        }
        assertEquals(0 to 0, starredCounts())
        val countsAtNotification = mutableListOf<Pair<Int, Int>>()
        val listener = object : SimpleMessagingListener() {
            override fun folderStatusChanged(changedAccountId: AccountId, folderId: Long) {
                if (changedAccountId == accountId && folderId == inbox) countsAtNotification += starredCounts()
            }
        }
        controller.addListener(listener)
        try {
            controller.setFlag(accountId, listOf(messageId), Flag.FLAGGED, true)
            awaitController()
            assertEquals(1 to 1, starredCounts())
            assertEquals(listOf(1 to 1), countsAtNotification)

            controller.setFlag(accountId, listOf(messageId), Flag.FLAGGED, false)
            awaitController()
            assertEquals(0 to 0, starredCounts())
            assertEquals(listOf(1 to 1, 0 to 0), countsAtNotification)

            // Pending processing is queued by the flag action itself.
            awaitController()
            if (backendSupportsFlags == true) {
                verify(backend).setFlag(serverFolder, listOf(uid), Flag.FLAGGED, true)
                verify(backend).setFlag(serverFolder, listOf(uid), Flag.FLAGGED, false)
            } else {
                verify(backends, times(2)).getBackend(accountId)
                verify(backend, never()).setFlag(any(), any(), any(), any())
            }
            assertNoTransport()
        } finally {
            controller.removeListener(listener)
        }
    }

    @Test
    fun pendingCommandInsertFailureRollsBackNativeFlagAndCannotAcknowledge() {
        val inbox = store.createFolders(listOf(CreateFolderInfo(
            serverId = "synthetic-inbox", name = "Synthetic remote Inbox", type = FolderType.INBOX,
            settings = FolderSettings(25, true, false, false, false, false),
        ))).single()
        val message = mail("Preserve flags").apply { uid = "synthetic-server-uid" }
        store.saveRemoteMessage(inbox, "synthetic-server-uid",
            saveData.createSaveMessageData(message, MessageDownloadState.FULL, message.subject))
        whenever(backend.supportsFlags).thenReturn(true)
        val beforePending = count("pending_commands")
        assertFalse(store.getMessages("messages.folder_id = ?", arrayOf(inbox.toString()), "messages.id") {
            it.isStarred
        }.single())
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_test_pending_insert BEFORE INSERT ON pending_commands " +
                "BEGIN SELECT RAISE(FAIL, 'synthetic pending command failure'); END")
        }
        var acknowledged = false
        try {
            try {
                controller.runLocalMessageTransaction(accountId) {
                    val loaded = controller.loadMessage(accountId, inbox, "synthetic-server-uid")
                    controller.setFlag(accountId, inbox, listOf(loaded), Flag.FLAGGED, true)
                }
                acknowledged = true
                fail("A local flag without its durable server command must not be acknowledged")
            } catch (exception: IllegalStateException) {
                assertEquals("Unable to enqueue pending command", exception.message)
                val failure = generateSequence(exception as Throwable) { it.cause }
                    .filterIsInstance<android.database.sqlite.SQLiteException>().firstOrNull()
                assertNotNull(failure)
                assertTrue(failure!!.message.orEmpty().contains("synthetic pending command failure"))
            }
            assertFalse(acknowledged)
            assertFalse(store.getMessages("messages.folder_id = ?", arrayOf(inbox.toString()), "messages.id") {
                it.isStarred
            }.single())
            assertEquals(beforePending, count("pending_commands"))
            verify(backend, never()).setFlag(any(), any(), any(), any())
            assertNoTransport()
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_test_pending_insert") }
        }
    }

    @Test
    fun folderSettingNotifiesAfterCommitOnlyWhenChanged() {
        val folder = remoteDrafts()
        val owner = stores.getMessageStore(accountId)
        val setting = app.smallthings.email.compat.legacy.mailstore.FolderSetting.VISIBLE
        val original = checkNotNull(owner.folderSettingSnapshot(folder))
        val value = !original.values.getValue(setting)
        val event = CountDownLatch(1)
        val observed = java.util.concurrent.atomic.AtomicInteger()
        val listener = app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener {
            assertFalse(localStore.database.execute(false) { it.inTransaction() })
            assertEquals(value, owner.folderSettingSnapshot(folder)?.values?.get(setting))
            observed.incrementAndGet()
            event.countDown()
        }
        // Drain folder creation notifications before observing this write.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        owner.addFolderSettingsChangedListener(listener)
        try {
            val saved = checkNotNull(owner.setFolderSettingIfCurrent(folder, original.revision, setting, value) {})
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(event.await(5, TimeUnit.SECONDS))
            assertFalse(checkNotNull(owner.setFolderSettingIfCurrent(folder, saved.snapshot.revision, setting, value) {}).changed)
            assertNull(owner.setFolderSettingIfCurrent(folder, original.revision, setting, !value) { error("stale admission") })
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(1, observed.get())
        } finally {
            owner.removeFolderSettingsChangedListener(listener)
        }
    }

    @Test
    fun rollbackDiscardsNotificationAndRepositoryCallbacksAndCommitPublishesAfterUnlock() {
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val draftId = saveDraft("Retained until commit")
        val uid = kotlin.requireNotNull(store.getMessageServerId(draftId))
        var storeEvents = 0
        var folderEvents = 0
        val storeListener = object : MessageListChangedListener {
            override fun onMessageListChanged() {
                assertFalse(localStore.database.execute(false) { it.inTransaction() })
                storeEvents++
            }
        }
        val folderListener = mock<MessagingListener>()
        doAnswer {
            assertFalse(localStore.database.execute(false) { it.inTransaction() })
            folderEvents++
            null
        }.whenever(folderListener).folderStatusChanged(any(), any())
        messageLists.addListener(accountId, storeListener)
        controller.addListener(folderListener)
        try {
            try {
                controller.runLocalMessageTransaction(accountId) {
                    controller.applyLocalMessageAction(accountId, draftsFolderId, uid,
                        MessagingController.LocalMessageAction.TRASH, trash)
                    localStore.notifyChange()
                    assertEquals(0, storeEvents)
                    assertEquals(0, folderEvents)
                    verify(notifications, never()).removeNewMailNotification(any(), any())
                    throw RejectSyntheticCommit()
                }
                fail("Expected rollback")
            } catch (_: RejectSyntheticCommit) {
                // No observer or notification may be published for this rolled-back move.
            }
            assertEquals(0, storeEvents)
            assertEquals(0, folderEvents)
            verify(notifications, never()).removeNewMailNotification(any(), any())
            assertEquals(draftsFolderId,
                store.getMessages("messages.id = ?", arrayOf(draftId.toString()), "messages.id") {
                    it.folderId
                }.single())
            controller.runLocalMessageTransaction(accountId) {
                controller.applyLocalMessageAction(accountId, draftsFolderId, uid,
                    MessagingController.LocalMessageAction.TRASH, trash)
                // Exercise the actual store observer boundary independently of bulk-move notification policy.
                localStore.notifyChange()
                assertEquals(0, storeEvents)
                assertEquals(0, folderEvents)
                verify(notifications, never()).removeNewMailNotification(any(), any())
            }
            assertTrue("Actual LocalStore callback was not published", storeEvents > 0)
            assertEquals(2, folderEvents)
            verify(notifications).removeNewMailNotification(eq(accountId), any())
            assertEquals(listOf(trash),
                store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId })
            assertNoTransport()
        } finally {
            messageLists.removeListener(storeListener)
            controller.removeListener(folderListener)
        }
    }

    @Test
    fun actualNotificationMonitorCanTakeDatabaseWhileTransactionalDeleteFinishes() {
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val draftId = saveDraft("Concurrent synthetic notification")
        val uid = kotlin.requireNotNull(store.getMessageServerId(draftId))
        val manager = mock<NewMailNotificationManager>()
        // This is the production synchronized monitor, not a test mutex.
        val newMailController = NewMailNotificationController(mock(), manager, mock(), mock())
        val notificationController = NotificationController(
            mock(), mock(), mock(), newMailController, TestLogger(),
        )
        controller.stop()
        controller = createController(notificationController)
        val notificationWorker = Executors.newSingleThreadExecutor()
        val transactionEntered = CountDownLatch(1)
        val notificationOwnsMonitor = CountDownLatch(1)
        val continueNotification = CountDownLatch(1)
        val transactionBodyFinished = CountDownLatch(1)
        val readDatabase = AtomicBoolean(false)
        val observedFolder = AtomicReference<Long>()
        whenever(manager.clearNewMailNotifications(accountId, false)).thenAnswer {
            notificationOwnsMonitor.countDown()
            check(continueNotification.await(10, TimeUnit.SECONDS))
            if (readDatabase.get()) {
                // Ordinary notification code owns the production monitor before taking SQLite.
                localStore.database.execute(true) {
                    observedFolder.set(store.getMessages("1 = 1", emptyArray(), "messages.id") {
                        it.folderId
                    }.single())
                }
            }
            emptyList<Int>()
        }
        whenever(manager.removeNewMailNotifications(eq(accountId), eq(true), any())).thenAnswer {
            assertFalse(localStore.database.execute(false) { it.inTransaction() })
            null
        }
        val transaction = workers.submit<Unit> {
            controller.runLocalMessageTransaction(accountId) {
                transactionEntered.countDown()
                check(notificationOwnsMonitor.await(10, TimeUnit.SECONDS))
                controller.applyLocalMessageAction(accountId, draftsFolderId, uid,
                    MessagingController.LocalMessageAction.TRASH, trash)
                transactionBodyFinished.countDown()
            }
        }
        var normalNotification: java.util.concurrent.Future<*>? = null
        var bodyFinished = false
        try {
            assertTrue(transactionEntered.await(10, TimeUnit.SECONDS))
            normalNotification = notificationWorker.submit {
                notificationController.clearNewMailNotifications(accountId, false)
            }
            bodyFinished = transactionBodyFinished.await(5, TimeUnit.SECONDS)
            // On regression, skip SQLite during cleanup so the test can report failure
            // without leaving the original two-lock deadlock hung.
            readDatabase.set(bodyFinished)
            continueNotification.countDown()
            kotlin.requireNotNull(normalNotification).get(10, TimeUnit.SECONDS)
            transaction.get(10, TimeUnit.SECONDS)
            assertTrue("Delete waited for notification monitor while holding SQLite", bodyFinished)
            assertEquals(trash, kotlin.requireNotNull(observedFolder.get()))
            verify(manager).removeNewMailNotifications(eq(accountId), eq(true), any())
            assertNoTransport()
        } finally {
            if (!bodyFinished) readDatabase.set(false)
            continueNotification.countDown()
            if (!transaction.isDone) transaction.cancel(true)
            normalNotification?.let { if (!it.isDone) it.cancel(true) }
            notificationWorker.shutdownNow()
            check(notificationWorker.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun unrelatedAmbientSqliteTransactionIsRejectedBeforeNotificationsCanEscape() {
        var actionRan = false
        localStore.database.execute(true) {
            try {
                controller.runLocalMessageTransaction(accountId) { actionRan = true }
                fail("A controller scope must own the actual outer commit")
            } catch (exception: IllegalStateException) {
                assertEquals("Local message transaction must own the outer SQLite transaction", exception.message)
            }
        }
        assertFalse(actionRan)
        controller.runLocalMessageTransaction(accountId) { actionRan = true }
        assertTrue(actionRan)
    }

    @Test
    fun postCommitListenerFailureDoesNotTurnCommittedFlagIntoRetryableFailure() {
        val draftId = saveDraft("Committed flag")
        val message = loadDraft(draftId)
        var subsequentListenerRan = false
        val throwing = mock<MessagingListener>()
        doThrow(IllegalStateException("synthetic observer failure"))
            .whenever(throwing).folderStatusChanged(any(), any())
        val subsequent = mock<MessagingListener>()
        doAnswer {
            assertFalse(localStore.database.execute(false) { it.inTransaction() })
            subsequentListenerRan = true
            null
        }.whenever(subsequent).folderStatusChanged(any(), any())
        controller.addListener(throwing)
        controller.addListener(subsequent)
        try {
            controller.runLocalMessageTransaction(accountId) {
                controller.setFlag(accountId, draftsFolderId, listOf(message), Flag.FLAGGED, true)
            }
            assertTrue(subsequentListenerRan)
            assertTrue(store.getMessages("messages.id = ?", arrayOf(draftId.toString()), "messages.id") {
                it.isStarred
            }.single())
            assertNoTransport()
        } finally {
            controller.removeListener(throwing)
            controller.removeListener(subsequent)
        }
    }

    @Test
    fun directNativeQueuePublishesOnlyAfterItsOwnCommit() {
        var storeEvents = 0
        val storeListener = object : MessageListChangedListener {
            override fun onMessageListChanged() {
                assertFalse(localStore.database.execute(false) { it.inTransaction() })
                storeEvents++
            }
        }
        messageLists.addListener(accountId, storeListener)
        try {
            val id = controller.queueMessageForSending(accountId, mail("Direct native queue"), "Direct native queue")
            assertTrue(storeEvents > 0)
            assertEquals("Direct native queue", messageSubject(id))
            assertEquals(SendState.READY, localStore.outboxStateRepository.getOutboxState(id).sendState)
            assertNoTransport()
        } finally {
            messageLists.removeListener(storeListener)
        }
    }

    @Test
    fun scopedEmptyCommandsCannotFollowSpamOrTrashAcrossFolderChanges() {
        val old = remoteEmptyTarget("old")
        val replacement = remoteEmptyTarget("replacement")
        account = account.copy(trashFolderId = old, spamFolderId = old)
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptySpam.create(old, "old", IncomingMailboxScope(account)))
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(old, "old", IncomingMailboxScope(account)))
        account = account.copy(trashFolderId = replacement, spamFolderId = replacement)
        controller.processPendingCommandsSynchronous(accountId)
        assertTrue(localStore.pendingCommands.isEmpty())
        verify(backends, never()).deleteAllMessages(any(), any())
    }

    @Test
    fun legacyUnscopedEmptyCommandsAndChangedServerIdentityLeaveRemoteMailAlone() {
        val target = remoteEmptyTarget("current")
        account = account.copy(trashFolderId = target, spamFolderId = target)
        for (name in listOf("empty_spam", "empty_trash")) {
            localStore.database.execute(true) {
                it.execSQL("INSERT INTO pending_commands(command, data) VALUES(?, ?)", arrayOf(name, "{}"))
            }
        }
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(target, "previous", IncomingMailboxScope(account)))
        controller.processPendingCommandsSynchronous(accountId)
        assertTrue(localStore.pendingCommands.isEmpty())
        verify(backends, never()).deleteAllMessages(any(), any())
    }

    @Test
    fun unreadableTargetedEmptyCommandRetainsTheOriginalAndFollowingWorkInOrder() {
        val folder = remoteEmptyTarget("current")
        account = account.copy(trashFolderId = folder, spamFolderId = folder)
        val unknown = """{"folderId":$folder,"folderServerId":"current","mailboxScope":{"future":2}}"""
        val missing = """{"folderId":$folder,"folderServerId":"current"}"""
        fun rows(): List<String> = localStore.database.execute(false) { db ->
            db.rawQuery("SELECT data FROM pending_commands ORDER BY id", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        }
        for ((name, row) in listOf("empty_trash" to unknown, "empty_spam" to missing)) {
            localStore.database.execute(true) {
                it.execSQL("INSERT INTO pending_commands(command, data) VALUES(?, ?)", arrayOf(name, row))
            }
            localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(
                folder, "current", IncomingMailboxScope(account),
            ))
            val original = rows()
            assertEquals(2, original.size)
            repeat(2) {
                val failure = assertThrows(MessagingException::class.java) {
                    controller.processPendingCommandsSynchronous(accountId)
                }
                assertFalse(failure.isPermanentFailure)
                assertEquals("Queued empty-folder action retained: unrecognized mailbox scope", failure.message)
                assertEquals(original, rows())
                verify(backends, never()).deleteAllMessages(any(), any())
            }
            localStore.database.execute(true) { it.delete("pending_commands", null, null) }
        }
    }

    private fun insertEmptyReviewRow(name: String, data: String) = localStore.database.execute(true) {
        it.execSQL("INSERT INTO pending_commands(command, data) VALUES(?, ?)", arrayOf(name, data))
    }

    private fun pendingData(): List<String> = localStore.database.execute(false) { db ->
        db.rawQuery("SELECT data FROM pending_commands ORDER BY id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    @Test
    fun confirmedDiscardPreservesRawBlockedQueueAndResumesSuccessorsInOrderAfterReopen() {
        val spam = remoteEmptyTarget("junk")
        val trash = remoteEmptyTarget("waste")
        account = account.copy(spamFolderId = spam, trashFolderId = trash)
        val raw = """{ "folderId":$spam,"folderServerId":"junk","futureOuter":12,"mailboxScope":{"future":2} }"""
        insertEmptyReviewRow("empty_spam", raw)
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(trash, "waste", IncomingMailboxScope(account)))
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptySpam.create(spam, "junk", IncomingMailboxScope(account)))
        val rows = pendingData()
        val calls = mutableListOf<String>()
        whenever(backends.deleteAllMessages(eq(account), any())).thenAnswer { calls.add(it.getArgument<String>(1)); false }
        val failure = assertThrows(MessagingException::class.java) { controller.processPendingCommandsSynchronous(accountId) }
        assertFalse(failure.isPermanentFailure)
        val selection = controller.heldMailActions(accountId, spam).single()
        assertEquals(HeldMailAction.Operation.EMPTY_SPAM, selection.operation)
        assertEquals(HeldMailAction.Disposition.UNREADABLE_MAILBOX, selection.disposition)
        assertTrue(controller.heldMailActions(accountId, trash).isEmpty())
        assertEquals(raw, rows.first())
        assertEquals(rows, pendingData())
        val fresh = createController(notifications)
        try {
            assertEquals(selection, fresh.heldMailActions(accountId, spam).single())
            assertEquals(HeldDiscardResult.REMOVED, fresh.discardHeldMailAction(accountId, spam, selection.key))
            assertEquals(HeldDiscardResult.ALREADY_ABSENT, fresh.discardHeldMailAction(accountId, spam, selection.key))
            assertEquals(rows.drop(1), pendingData())
            assertTrue(calls.isEmpty())
        } finally { fresh.stop() }
        val replay = createController(notifications)
        try {
            repeat(2) { replay.processPendingCommandsSynchronous(accountId) }
            assertEquals(listOf("waste", "junk"), calls)
            assertTrue(pendingData().isEmpty())
        } finally { replay.stop() }
        assertNoTransport()
    }

    @Test
    fun staleEmptyConfirmationRejectsChangedAccountRawRowAndReusedIdenticalId() {
        val folder = remoteEmptyTarget("junk")
        account = account.copy(spamFolderId = folder)
        val raw = """{"folderId":$folder,"folderServerId":"junk"}"""
        insertEmptyReviewRow("empty_spam", raw)
        fun key() = controller.heldMailActions(accountId, folder).single().key
        fun discard(key: HeldMailAction.Key) = controller.discardHeldMailAction(accountId, folder, key)
        val first = key()
        assertEquals(HeldDiscardResult.CHANGED, controller.discardHeldMailAction(AccountIdFactory.create(), folder, first))
        val original = account
        account = original.copy(incomingServerSettings = original.incomingServerSettings.copy(host = "other.invalid"))
        assertEquals(HeldDiscardResult.CHANGED, discard(first))
        assertTrue(key().revision != first.revision)
        account = original.copy(spamFolderId = null)
        assertEquals(HeldDiscardResult.CHANGED, discard(first))
        account = original
        val changed = raw + " "
        localStore.database.execute(true) {
            it.execSQL("UPDATE pending_commands SET data = ? WHERE id = ?", arrayOf<Any>(changed, first.id))
        }
        assertEquals(HeldDiscardResult.CHANGED, discard(first))
        assertEquals(listOf(changed), pendingData())
        val second = key()
        assertEquals(HeldDiscardResult.REMOVED, discard(second))
        insertEmptyReviewRow("empty_spam", changed)
        assertEquals(second.id, localStore.pendingCommands.single().databaseId)
        assertEquals(HeldDiscardResult.CHANGED, discard(second))
        val third = key()
        assertTrue(second.revision != third.revision)
        assertEquals(HeldDiscardResult.CHANGED, discard(second))
        assertEquals(HeldDiscardResult.REMOVED, discard(third))
        verify(backends, never()).deleteAllMessages(any(), any())
        assertNoTransport()
    }

    @Test
    fun emptyWithoutOriginalServerIdCanBeReviewedFromAnotherFolderInItsAccount() {
        val reused = remoteEmptyTarget("new-folder")
        val other = remoteEmptyTarget("other")
        for (raw in listOf("""{"folderId":$reused}""", """{"folderId":$reused,"folderServerId":""}""")) {
            insertEmptyReviewRow("empty_trash", raw)
            val key = controller.heldMailActions(accountId, other).single().also {
                assertEquals(HeldMailAction.Disposition.ORIGINAL_FOLDER_UNAVAILABLE, it.disposition)
            }.key
            assertTrue(controller.heldMailActions(AccountIdFactory.create(), other).isEmpty())
            assertEquals(listOf(raw), pendingData())
            assertEquals(HeldDiscardResult.REMOVED, controller.discardHeldMailAction(accountId, other, key))
        }
        verify(backends, never()).deleteAllMessages(any(), any())
        assertNoTransport()
    }

    @Test
    fun normalEmptyInsertionRetiresAnInheritedGenerationForTheReusedId() {
        val folder = remoteEmptyTarget("inherited")
        val raw = """{"folderId":$folder,"folderServerId":"inherited"}"""
        val serializer = PendingCommandSerializer.getInstance()
        val entry = serializer.unserialize(0, "empty_spam", raw)
        localStore.addPendingCommand(entry)
        val key = controller.heldMailActions(accountId, folder).single().key
        val original = pendingData()
        // Model an import from an older writer that retained unrelated generic metadata.
        localStore.database.execute(true) { it.delete("pending_commands", null, null) }
        localStore.addPendingCommand(entry)
        assertEquals(original, pendingData())
        assertEquals(key.id, localStore.pendingCommands.single().databaseId)
        assertEquals(HeldDiscardResult.CHANGED, controller.discardHeldMailAction(accountId, folder, key))
        assertTrue(key != controller.heldMailActions(accountId, folder).single().key)
        verify(backends, never()).deleteAllMessages(any(), any())
        assertNoTransport()
    }

    @Test
    fun existingMcpReviewUsesOrphanContextRevisionAndCommitPermissionForEmptyTrash() {
        val replaced = remoteEmptyTarget("new-name")
        val other = remoteEmptyTarget("other")
        val raw = """{"folderId":$replaced,"folderServerId":"old-name","mailboxScope":{"future":"private-fixture"}}"""
        insertEmptyReviewRow("empty_trash", raw)
        insertEmptyReviewRow("empty_spam", "{}")
        val tools = McpHeldFolderTools(controller, accounts)
        fun call(name: String, folder: Long, values: Map<String, Any?> = emptyMap(), allow: Boolean = true,
            reviewer: String = "mcp/fixture-a/1/1"): Map<String, Any?> {
            val args = values + mapOf("account_id" to accountId.toString(), "folder_id" to folder.toString(),
                "connection_token" to "a".repeat(64), "operation_id" to "fixture-empty")
            val command = McpToolCodec.parse(name, McpJson.parseObject(McpJson.encode(args))) as MailCommand.Application
            return tools.execute(checkNotNull(command.accountId), command.action as MailCommand.AppAction.Held, reviewer) { write ->
                check(allow)
                write()
            }
        }
        val list = "folders.list_held_actions"
        val discard = "folders.discard_held_action"
        fun row(folder: Long) = McpWire.objectValue((call(list, folder)["actions"] as List<*>).single())
        val reviewed = row(other)
        assertTrue(reviewed.containsKey("message_count"))
        assertNull(reviewed["message_count"])
        assertEquals("empty_trash", reviewed["operation"])
        assertEquals("original_folder_unavailable", reviewed["disposition"])
        assertFalse(McpJson.encode(reviewed).contains("private-fixture"))
        val confirmation = reviewed.filterKeys { it == "held_id" || it == "expected_revision" }
        assertTrue(row(replaced)["expected_revision"] != reviewed["expected_revision"])
        assertEquals("changed", call(discard, replaced, confirmation)["status"])
        for (reviewer in listOf("mcp/fixture-b/1/1", "mcp/fixture-a/2/1", "mcp/fixture-a/1/2")) {
            assertEquals("changed", call(discard, other, confirmation, reviewer = reviewer)["status"])
        }
        assertThrows(IllegalStateException::class.java) { call(discard, other, confirmation, allow = false) }
        assertEquals(listOf(raw, "{}"), pendingData())
        localStore.database.execute(true) {
            it.execSQL("UPDATE folders SET server_id = ? WHERE id = ?", arrayOf<Any>("old-name", replaced))
        }
        assertEquals("changed", call(discard, other, confirmation)["status"])
        assertEquals(emptyList<Any>(), call(list, other)["actions"])
        val current = row(replaced)
        assertEquals("unreadable_mailbox", current["disposition"])
        val selected = current.filterKeys { it == "held_id" || it == "expected_revision" }
        assertEquals("removed", call(discard, replaced, selected)["status"])
        assertEquals("already_absent", call(discard, replaced, selected)["status"])
        assertEquals(listOf("{}"), pendingData())
        verify(backends, never()).deleteAllMessages(any(), any())
        assertNoTransport()
    }

    @Test fun committedOfflineDeleteChecksRemoteGenerationBeforeTheFirstSync() = replayStagedDelete(remoteGeneration = 12L)
    @Test fun committedOfflineDeleteStillAppliesInTheOriginalGeneration() = replayStagedDelete(remoteGeneration = 11L)

    private fun replayStagedDelete(remoteGeneration: Long) {
        val folder = remoteEmptyTarget("delete-inbox")
        account = account.copy(trashFolderId = folder, deletePolicy = DeletePolicy.ON_DELETE)
        whenever(deleteDecider.isDeleteImmediately(accountId, folder)).thenReturn(true)
        store.setFolderExtraNumber(folder, "imapUidValidity", 11L)
        val selected = remoteDraft(folder, "Original cached mail", "1")
        var deletions = 0
        val remote = object : TestImapFolder("delete-inbox") {
            override fun deleteMessages(messages: List<ImapMessage>) {
                assertThat(mode).isEqualTo(OpenMode.READ_WRITE)
                assertThat(messages.map { it.uid }).isEqualTo(listOf("1"))
                deletions++
            }
        }.apply { setUidValidity(remoteGeneration) }
        val folders = TestImapStore().apply { addFolder(remote) }
        val imap = ImapBackend("test", mock(), folders, mock(), mock(), mock(), mock())
        whenever(backends.getBackend(accountId)).thenReturn(imap)
        val done = CompletableFuture<Int>()
        controller.prepareUiDeletion(listOf(deleteRow(folder, selected)), false).submit { done.complete(it) }
        assertThat(done.get(10, TimeUnit.SECONDS)).isEqualTo(0)
        awaitConsumerReplay()
        val originalGeneration = remoteGeneration == 11L
        assertThat(deletions).isEqualTo(if (originalGeneration) 1 else 0)
        assertThat(localStore.pendingCommands.isEmpty()).isEqualTo(originalGeneration)
        assertThat(remote.isClosed).isTrue()
        createController(notifications).also { fresh ->
            try { fresh.processPendingCommandsSynchronous(accountId) } finally { fresh.stop() }
        }
        assertThat(deletions).isEqualTo(if (originalGeneration) 1 else 0)
        assertNoTransport()
    }

    @Test
    fun consumerHeldPagesBoundSqlAndWireWorkAndDiscardOnlyTheSelectedRevision() {
        val folder = remoteEmptyTarget("consumer-held-source")
        val unrelated = remoteEmptyTarget("consumer-held-unrelated")
        fun seed(target: Long, uid: String) {
            localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(target, true, Flag.SEEN, listOf(uid)).apply {
                needsReview = true
                sourceServerId = "Synthetic source with a deliberately long display name ".repeat(3)
            })
        }
        seed(unrelated, "1")
        repeat(28) { seed(folder, (it + 2).toString()) }
        val original = localStore.pendingCommands.map { it.databaseId }
        val tools = McpHeldFolderTools(controller, accounts)
        fun call(
            name: String, values: Map<String, Any?>, allow: Boolean = true,
        ): Map<String, Any?> {
            val args = values + mapOf("account_id" to accountId.toString(), "folder_id" to folder.toString(),
                "connection_token" to "a".repeat(64), "operation_id" to "fixture-held")
            val command = McpToolCodec.parse(name, McpJson.parseObject(McpJson.encode(args))) as MailCommand.Application
            return tools.execute(checkNotNull(command.accountId), command.action as MailCommand.AppAction.Held, "mcp/fixture-a/1/1") { write ->
                check(allow) { "Review permission withdrawn" }
                write()
            }
        }
        val list = "folders.list_held_actions"
        val discard = "folders.discard_held_action"
        assertThrows(IllegalStateException::class.java) { call(list, mapOf("limit" to 25), allow = false) }
        assertTrue(localStore.pendingCommands.filterIsInstance<MessagingControllerCommands.PendingFolderMutation>().all { it.reviewId == null })
        val empty = call(list, mapOf("limit" to 1))
        assertEquals(emptyList<Any>(), empty["actions"])
        assertEquals(original.first().toString(), empty["next_after_id"])
        val rows = mutableListOf<Map<String, Any?>>()
        var after = empty["next_after_id"] as String?
        do {
            val page = call(list, mapOf("after_id" to checkNotNull(after), "limit" to 25))
            val part = (page.getValue("actions") as List<*>).map(McpWire::objectValue)
            assertTrue(part.isNotEmpty())
            assertTrue(McpJson.encode(page).toByteArray(Charsets.UTF_8).size <= 2048)
            if (rows.isEmpty()) {
                assertTrue(part.size < 25)
                assertTrue((localStore.pendingCommands.last() as MessagingControllerCommands.PendingFolderMutation).reviewId == null)
            }
            rows.addAll(part)
            val next = page["next_after_id"] as String?
            assertTrue(next == null || next.toLong() > checkNotNull(after).toLong())
            after = next
        } while (after != null)
        assertEquals(original.drop(1), rows.map { (it.getValue("held_id") as String).toLong() })
        assertTrue(rows.all { it["operation"] == "read" && it["disposition"] == "unconfirmed" && it["truncated_fields"] == listOf("source") })
        val selected = rows.first().filterKeys { it == "held_id" || it == "expected_revision" }
        val stale = selected + ("expected_revision" to rows.last().getValue("expected_revision"))
        assertEquals("changed", call(discard, stale)["status"])
        assertThrows(IllegalStateException::class.java) { call(discard, selected, allow = false) }
        assertEquals(original, localStore.pendingCommands.map { it.databaseId })
        assertEquals("removed", call(discard, selected)["status"])
        assertEquals("already_absent", call(discard, selected)["status"])
        assertEquals(original - original[1], localStore.pendingCommands.map { it.databaseId })
        verify(backend, never()).setFlag(any(), any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun explicitReviewDiscardsOnlyItsOriginalHeldRevisionAndPreservesTheTransferReceipt() {
        val source = remoteEmptyTarget("review-source")
        val target = remoteEmptyTarget("review-target")
        val unrelated = remoteEmptyTarget("review-other")
        val messageId = remoteDraft(target, "Local transfer copy", "local-synthetic")
        val held = MessagingControllerCommands.PendingMoveOrCopy.create(source, target, false, mapOf("1" to "local-synthetic")).apply {
            needsReview = true
            transferStarted = true
            movedUidValidity = 22L
            movedUids = mapOf("1" to "41")
        }
        localStore.addPendingCommand(held)
        localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(unrelated, true, Flag.SEEN, listOf("2")))
        val action = controller.heldMailActions(accountId, source).single()
        val targetSelection = controller.heldMailActions(accountId, target).single()
        assertThat(action.disposition).isEqualTo(HeldMailAction.Disposition.TRANSFER_ACKNOWLEDGED)
        assertThat(controller.heldMailActions(accountId, unrelated).isEmpty()).isTrue()
        assertThat(controller.discardHeldMailAction(AccountIdFactory.create(), source, action.key)).isEqualTo(HeldDiscardResult.CHANGED)
        assertThat(controller.discardHeldMailAction(accountId, unrelated, action.key)).isEqualTo(HeldDiscardResult.CHANGED)
        val otherId = localStore.pendingCommands.last().databaseId
        assertThat(controller.discardHeldMailAction(accountId, source, action.key.copy(id = otherId))).isEqualTo(HeldDiscardResult.CHANGED)
        assertThat(controller.discardHeldMailAction(accountId, source, action.key.copy(revision = "older"))).isEqualTo(HeldDiscardResult.CHANGED)
        val before = localStore.pendingCommands.first() as MessagingControllerCommands.PendingFolderMutation
        val expectedReceipt = before.movedUids
        assertThat(controller.discardHeldMailAction(accountId, target, targetSelection.key)).isEqualTo(HeldDiscardResult.REMOVED)
        assertThat(controller.discardHeldMailAction(accountId, source, action.key)).isEqualTo(HeldDiscardResult.ALREADY_ABSENT)
        assertThat(localStore.pendingCommands.map { it.databaseId }).isEqualTo(listOf(otherId))
        val raw = localStore.database.execute(false) { db ->
            db.rawQuery("SELECT value_text FROM account_extra_values WHERE name = ?", arrayOf("reviewedTransfer/" + before.reviewId))
                .use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) }
        }
        val archived = PendingCommandSerializer.getInstance().unserialize(before.databaseId, before.commandName, raw)
            as MessagingControllerCommands.PendingFolderMutation
        assertThat(archived.movedUids).isEqualTo(expectedReceipt)
        assertThat(archived.movedUidValidity).isEqualTo(22L)
        assertThat(messageSubject(messageId)).isEqualTo("Local transfer copy")
        verify(backend, never()).moveMessages(any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun reusedPendingIdRequiresAnewConfirmationAndReleasesQuotaOnlyAfterLastEligibleDiscard() {
        val folder = remoteEmptyTarget("review-cache")
        store.saveRemoteMessage(folder, "55", saveData.createSaveMessageData(mail("Cached message"), MessageDownloadState.FULL))
        val cached = checkNotNull(localStore.getFolder(folder).getMessage("55"))
        val owner = app.smallthings.email.legacy.storage.messages.ManagedMailParts(localStore.database,
            storageFiles.createStorageFilesProvider(accountId)) { account }
        fun cachedPart() = owner.batch(0, 200).single { it.id == cached.messagePartId }
        fun queueHeld() = localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(folder, true, Flag.SEEN,
            listOf("1")).apply { needsReview = true })
        queueHeld()
        val stale = controller.heldMailActions(accountId, folder).single().key
        assertThat(owner.eligible(cachedPart())).isFalse()
        assertThat(controller.discardHeldMailAction(accountId, folder, stale)).isEqualTo(HeldDiscardResult.REMOVED)
        queueHeld() // SQLite reuses the last ordinary integer primary key.
        val fresh = controller.heldMailActions(accountId, folder).single().key
        assertThat(fresh.id).isEqualTo(stale.id)
        assertThat(controller.discardHeldMailAction(accountId, folder, stale)).isEqualTo(HeldDiscardResult.CHANGED)
        assertThat(owner.eligible(cachedPart())).isFalse()
        assertThat(controller.discardHeldMailAction(accountId, folder, fresh)).isEqualTo(HeldDiscardResult.REMOVED)
        val reclaimable = cachedPart()
        assertThat(owner.eligible(reclaimable)).isTrue()
        assertThat(owner.remove(app.smallthings.email.legacy.ui.settings.general.StorageCategory.OFFLINE_MESSAGES,
            owner.item(reclaimable).id) { true }).isTrue()
        assertThat(messageSubject(cached.databaseId)).isEqualTo("Cached message")
        assertNoTransport()
    }

    private enum class ReplayTransfer { RETRY_FLAG, REBUILT_DESTINATION, NO_UIDPLUS, LEGAL_OMISSION, COPY_OMISSION, OMITTED_FLAG_TARGET, MALFORMED, COPY_MALFORMED, PARTIAL_RECEIPT, INTERRUPTED }

    @Test fun restartCompletesOnlyTheAcknowledgedMoveReadFlag() = checkTransferReplay(ReplayTransfer.RETRY_FLAG)
    @Test fun rebuiltDestinationKeepsLocalCopyAndNeverFlagsReusedUid() = checkTransferReplay(ReplayTransfer.REBUILT_DESTINATION)
    @Test fun nonUidPlusMoveMarksSourceAndRecordsSuccessWithoutDestinationUids() = checkTransferReplay(ReplayTransfer.NO_UIDPLUS)
    @Test fun partialCopyUidRetainsLocalPayloadWithoutMovingAgain() = checkTransferReplay(ReplayTransfer.PARTIAL_RECEIPT)
    @Test fun uidPlusMayOmitCopyUidOnSuccessfulMove() = checkTransferReplay(ReplayTransfer.LEGAL_OMISSION)
    @Test fun copyWithoutCopyUidKeepsSourceAndCompletesOnce() = checkTransferReplay(ReplayTransfer.COPY_OMISSION)
    @Test fun malformedCopyReceiptNeverRekeysOrRepeats() = checkTransferReplay(ReplayTransfer.COPY_MALFORMED)
    @Test fun omittedFlagTargetIsAcknowledgedButNeverReplayed() = checkTransferReplay(ReplayTransfer.OMITTED_FLAG_TARGET)
    @Test fun malformedMoveEvidenceHoldsTheLocalCopyWithoutReplay() = checkTransferReplay(ReplayTransfer.MALFORMED)
    @Test fun interruptedTransferRetainsLocalPayloadWithoutMovingAgain() = checkTransferReplay(ReplayTransfer.INTERRUPTED)

    private fun checkTransferReplay(scenario: ReplayTransfer) {
        val source = remoteEmptyTarget("source")
        val target = remoteEmptyTarget("target")
        store.setFolderExtraNumber(source, "imapUidValidity", 11)
        store.setFolderExtraNumber(target, "imapUidValidity", 22)
        val id = remoteDraft(source, "Local payload", "1")
        var moves = 0
        var sourceReads = 0
        var targetReads = 0
        val origin = object : TestImapFolder("source") {
            override val supportsUidPlus = scenario != ReplayTransfer.NO_UIDPLUS
            override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
                assertThat(messages.map { it.uid }).isEqualTo(listOf("1"))
                assertThat(flags).isEqualTo(setOf(Flag.SEEN))
                assertThat(value).isTrue()
                sourceReads++
            }

            override fun copyWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
                moves++
                return when (scenario) {
                    ReplayTransfer.COPY_OMISSION -> null
                    ReplayTransfer.COPY_MALFORMED -> ImapMoveReceipt.unusable
                    else -> error("Unexpected COPY")
                }
            }

            override fun moveWithReceipt(messages: List<ImapMessage>, folder: ImapFolder): ImapMoveReceipt? {
                moves++
                return when (scenario) {
                    ReplayTransfer.NO_UIDPLUS, ReplayTransfer.LEGAL_OMISSION, ReplayTransfer.OMITTED_FLAG_TARGET -> null
                    ReplayTransfer.MALFORMED -> ImapMoveReceipt.unusable
                    ReplayTransfer.INTERRUPTED -> throw MessagingException("Disconnected during synthetic transfer")
                    ReplayTransfer.PARTIAL_RECEIPT -> ImapMoveReceipt(22L, mapOf("2" to "41"))
                    else -> ImapMoveReceipt(22L, mapOf("1" to "41"))
                }
            }
        }.apply { setUidValidity(11L) }
        var allowFlags = false
        val destination = object : TestImapFolder("target") {
            override fun open(mode: OpenMode) {
                if (scenario == ReplayTransfer.LEGAL_OMISSION || scenario == ReplayTransfer.COPY_OMISSION) {
                    error("Write-only destination may accept a transfer without permitting SELECT")
                }
                super.open(mode)
            }

            override fun setFlags(messages: List<ImapMessage>, flags: Set<Flag>, value: Boolean) {
                assertThat(messages.map { it.uid }).isEqualTo(listOf("41"))
                if (!allowFlags) throw MessagingException("Destination temporarily offline")
                targetReads++
            }
        }.apply { setUidValidity(22L) }
        val folders = TestImapStore().apply { addFolder(origin); addFolder(destination) }
        val imap = ImapBackend("test", mock(), folders, mock(), mock(), mock(), mock())
        whenever(backends.getBackend(accountId)).thenReturn(imap)
        val message = checkNotNull(localStore.getFolder(source).getLiveMessage(id))
        val moved = controller.moveOrCopyMessageSynchronous(accountId, source, listOf(message), target,
            when (scenario) {
                ReplayTransfer.LEGAL_OMISSION -> MessagingController.MoveOrCopyFlavor.MOVE
                ReplayTransfer.COPY_OMISSION, ReplayTransfer.COPY_MALFORMED -> MessagingController.MoveOrCopyFlavor.COPY
                else -> MessagingController.MoveOrCopyFlavor.MOVE_AND_MARK_AS_READ
            }).getValue(id)
        awaitConsumerReplay()
        assertThat(moves).isEqualTo(1)
        allowFlags = true
        if (scenario == ReplayTransfer.REBUILT_DESTINATION) destination.setUidValidity(23L)
        createController(notifications).also { fresh ->
            try {
                repeat(2) { runCatching { fresh.processPendingCommandsSynchronous(accountId) } }
            } finally { fresh.stop() }
        }
        assertThat(moves).isEqualTo(1)
        assertThat(sourceReads).isEqualTo(if (scenario == ReplayTransfer.NO_UIDPLUS) 1 else 0)
        assertThat(targetReads).isEqualTo(if (scenario == ReplayTransfer.RETRY_FLAG) 1 else 0)
        if (scenario == ReplayTransfer.COPY_OMISSION || scenario == ReplayTransfer.COPY_MALFORMED) {
            assertThat(messageSubject(id)).isEqualTo("Local payload")
        }
        val completed = scenario in setOf(ReplayTransfer.NO_UIDPLUS, ReplayTransfer.LEGAL_OMISSION, ReplayTransfer.COPY_OMISSION, ReplayTransfer.RETRY_FLAG)
        assertThat(localStore.pendingCommands.isEmpty()).isEqualTo(completed)
        if (!completed) {
            val held = localStore.pendingCommands.single() as MessagingControllerCommands.PendingFolderMutation
            assertThat(held.needsReview).isTrue()
            val disposition = controller.heldMailActions(accountId, source).single().disposition
            if (scenario == ReplayTransfer.INTERRUPTED) {
                assertThat(disposition).isEqualTo(HeldMailAction.Disposition.TRANSFER_UNCERTAIN)
            } else if (scenario == ReplayTransfer.OMITTED_FLAG_TARGET) {
                assertThat(held.transferWithoutUidMap).isTrue()
                assertThat(disposition).isEqualTo(HeldMailAction.Disposition.TRANSFER_ACKNOWLEDGED)
            } else if (scenario in setOf(ReplayTransfer.PARTIAL_RECEIPT, ReplayTransfer.MALFORMED, ReplayTransfer.COPY_MALFORMED)) {
                assertThat(disposition).isEqualTo(HeldMailAction.Disposition.PARTIAL_RECEIPT)
            }
            assertThat(messageSubject(moved)).isEqualTo("Local payload")
        }
        assertNoTransport()
    }

    @Test
    fun laterSuccessfulSyncCannotSupplyOriginalGenerationForAnOfflineQueuedFlag() {
        val folder = remoteEmptyTarget("once-unverified")
        val selected = remoteDraft(folder, "Local cached copy", "1")
        localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(folder, true, Flag.FLAGGED, listOf("1")).apply {
            mailboxScope = IncomingMailboxScope(account)
            sourceServerId = "once-unverified"
            uidValidity = null
        })
        store.setFolderExtraNumber(folder, "imapUidValidity", 27L)
        localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(folder, true, Flag.SEEN, listOf("2")).apply {
            mailboxScope = IncomingMailboxScope(account)
            sourceServerId = "once-unverified"
            uidValidity = 27L
        })
        runCatching { controller.processPendingCommandsSynchronous(accountId) }
        controller.processPendingCommandsSynchronous(accountId)
        val held = localStore.pendingCommands.single() as MessagingControllerCommands.PendingSetFlag
        assertThat(held.needsReview).isTrue()
        assertThat(held.uidValidity == null).isTrue()
        assertThat(held.uids).isEqualTo(listOf("1"))
        assertThat(messageSubject(selected)).isEqualTo("Local cached copy")
        verify(backend, never()).setFlag("once-unverified", listOf("1"), Flag.FLAGGED, true)
        verify(backend).setFlag("once-unverified", listOf("2"), Flag.SEEN, true)
        assertNoTransport()
    }

    @Test
    fun reviewRequiredWorkRetainsItsEvidenceWhileLaterBoundWorkProceeds() {
        val folder = remoteEmptyTarget("source")
        val second = remoteEmptyTarget("other")
        val stale = MessagingControllerCommands.PendingSetFlag.create(folder, true, Flag.SEEN, listOf("1"))
        val valid = MessagingControllerCommands.PendingSetFlag.create(second, true, Flag.FLAGGED, listOf("1")).apply {
            sourceServerId = "other"
            mailboxScope = IncomingMailboxScope(account)
            uidValidity = 1
        }
        localStore.addPendingCommand(stale)
        localStore.addPendingCommand(valid)
        val id = localStore.pendingCommands.first().databaseId
        runCatching { controller.processPendingCommandsSynchronous(accountId) }
        controller.processPendingCommandsSynchronous(accountId)
        val held = localStore.pendingCommands.single() as MessagingControllerCommands.PendingSetFlag
        assertThat(held.databaseId).isEqualTo(id)
        assertThat(held.needsReview).isTrue()
        assertThat(held.uids).isEqualTo(listOf("1"))
        verify(backend, never()).setFlag("source", listOf("1"), Flag.SEEN, true)
        verify(backend).setFlag("other", listOf("1"), Flag.FLAGGED, true)
    }

    @Test
    fun queuedPopDeletionUsesItsOriginalMailboxButRequiresNoImapGeneration() {
        val folder = remoteEmptyTarget("pop-inbox")
        val settings = account.incomingServerSettings.copy(type = "pop3")
        account = account.copy(incomingServerSettings = settings)
        val original = account
        fun enqueue() = localStore.addPendingCommand(MessagingControllerCommands.PendingDelete.create(folder, listOf("opaque-id")).apply {
            sourceServerId = "pop-inbox"
            mailboxScope = IncomingMailboxScope(original)
        })
        enqueue()
        controller.processPendingCommandsSynchronous(accountId)
        verify(backend).deleteMessages("pop-inbox", listOf("opaque-id"))
        enqueue()
        account = original.copy(incomingServerSettings = settings.copy(host = "different.invalid"))
        runCatching { controller.processPendingCommandsSynchronous(accountId) }
        val held = localStore.pendingCommands.single() as MessagingControllerCommands.PendingDelete
        assertThat(held.needsReview).isTrue()
        verify(backend, times(1)).deleteMessages("pop-inbox", listOf("opaque-id"))
    }

    @Test
    fun upgradedUidOnlyReadCommandKeepsItsEvidenceAndLeavesTheReplacementUnread() {
        val folder = remoteEmptyTarget("legacy-inbox")
        store.setFolderExtraNumber(folder, "imapUidValidity", 12L)
        val replacement = remoteDraft(folder, "Replacement in a different incarnation", "1")
        localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(folder, true, Flag.SEEN, listOf("1")))
        val id = localStore.pendingCommands.single().databaseId
        repeat(2) { runCatching { controller.processPendingCommandsSynchronous(accountId) } }
        verify(backend, never()).setFlag("legacy-inbox", listOf("1"), Flag.SEEN, true)
        assertThat(localStore.pendingCommands.map { it.databaseId }).isEqualTo(listOf(id))
        assertThat(messageSubject(replacement)).isEqualTo("Replacement in a different incarnation")
        assertNoTransport()
    }

    @Test
    fun deniedImapDnsKeepsQueuedReadFlagForNextSync() {
        val folderId = remoteEmptyTarget("INBOX")
        val uids = listOf("101")
        localStore.addPendingCommand(MessagingControllerCommands.PendingSetFlag.create(folderId, true, Flag.SEEN, uids).apply {
            mailboxScope = IncomingMailboxScope(account)
            sourceServerId = "INBOX"
            uidValidity = 1L
        })
        val commandId = localStore.pendingCommands.single().databaseId
        val denial = SecurityException("Synthetic network denial")
        var lookups = 0
        val imapSettings = mock<ImapSettings> { on { host } doReturn "offline.invalid" }
        val connection = RealImapConnection(
            settings = imapSettings, socketFactory = mock(), oauthTokenProvider = null,
            connectionGeneration = 1,
            resolveHost = {
                lookups++
                throw denial
            },
        )
        val manager = mock<ImapConnectionManager> { on { getConnection() } doReturn connection }
        val folder = RealImapFolder(mock(), manager, "INBOX")
        var offline = true
        doAnswer {
            if (offline) folder.open(OpenMode.READ_WRITE)
            Unit
        }.whenever(backend).setFlag("INBOX", uids, Flag.SEEN, true)

        val error = assertThrows(MessagingException::class.java) { controller.processPendingCommandsSynchronous(accountId) }
        assertFalse(error.isPermanentFailure)
        assertSame(denial, error.cause?.cause)
        assertFalse(connection.isConnected)
        assertEquals(1, lookups)
        assertEquals(commandId, localStore.pendingCommands.single().databaseId)

        offline = false
        controller.processPendingCommandsSynchronous(accountId)
        verify(backend, times(2)).setFlag("INBOX", uids, Flag.SEEN, true)
        assertTrue(localStore.pendingCommands.isEmpty())
    }

    @Test
    fun scopedEmptyRetryRemainsBoundToConfirmedFolder() {
        val target = remoteEmptyTarget("confirmed")
        account = account.copy(trashFolderId = target)
        var attempts = 0
        whenever(backends.deleteAllMessages(account, "confirmed")).thenAnswer {
            if (++attempts == 1) throw app.smallthings.email.core.common.exception.MessagingException("temporary failure")
            true
        }
        localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(target, "confirmed", IncomingMailboxScope(account)))

        assertThrows(app.smallthings.email.core.common.exception.MessagingException::class.java) {
            controller.processPendingCommandsSynchronous(accountId)
        }
        assertEquals(1, localStore.pendingCommands.size)
        controller.processPendingCommandsSynchronous(accountId)

        verify(backends, times(2)).deleteAllMessages(account, "confirmed")
        assertTrue(localStore.pendingCommands.isEmpty())
    }

    @Test
    fun changedEndpointOrUsernamePreventsReplayDespiteIdenticalFolderAndAccountId() {
        val target = remoteEmptyTarget("Trash")
        account = account.copy(trashFolderId = target)
        val original = account
        val settings = original.incomingServerSettings
        for (replacement in listOf(settings.copy(host = "other.invalid"), settings.copy(username = "other"))) {
            localStore.addPendingCommand(MessagingControllerCommands.PendingEmptyTrash.create(target, "Trash", IncomingMailboxScope(original)))
            account = original.copy(incomingServerSettings = replacement)
            controller.processPendingCommandsSynchronous(accountId)
            assertTrue(localStore.pendingCommands.isEmpty())
        }
        verify(backends, never()).deleteAllMessages(any(), any())
    }

    @Test
    fun mailboxScopeExcludesSecretsAndIgnoresPasswordRotation() {
        account = account.copy(
            oAuthState = "secret-session",
            incomingServerSettings = account.incomingServerSettings.copy(
                password = "secret-password", extra = mapOf("unknown" to "secret-extra"),
            ),
        )
        val command = MessagingControllerCommands.PendingEmptySpam.create(42L, "Spam", IncomingMailboxScope(account))
        val data = PendingCommandSerializer.getInstance().serialize(command)
        assertTrue(!data.contains("secret-"))
        val restored = PendingCommandSerializer.getInstance().unserialize(1, command.commandName, data) as
            MessagingControllerCommands.PendingEmptySpam
        assertTrue(restored.mailboxScope.matches(account.copy(incomingServerSettings = account.incomingServerSettings.newPassword("replacement"))))
    }

    private fun remoteEmptyTarget(serverId: String): Long = store.createFolders(listOf(CreateFolderInfo(
        serverId = serverId, name = serverId, type = FolderType.REGULAR,
        settings = FolderSettings(25, true, false, false, false, false),
    ))).single().also { store.setFolderExtraNumber(it, "imapUidValidity", 1L) }

    @Test
    fun staleAttemptCannotSettleOrReleaseAClaimEvenAfterPartialReceiptWrite() {
        val id = controller.queueMessageForSending(accountId, mail("Local journal only"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val uid = deleteRow(folder, id).reference.uid
        val journal = localStore.outboxStateRepository
        assertNull(journal.claimSubmission(id, folder, "$uid-stale"))
        val claim = checkNotNull(journal.claimSubmission(id, folder, uid))
        assertNull(journal.claimSubmission(id, folder, uid))
        assertFalse(journal.pauseForDelete(id, folder, uid))
        assertThrows(IllegalStateException::class.java) { journal.markAccepted(id, "stale") }
        faultTrigger("receipt", "UPDATE", "outbox_state")
        assertThrows(SQLiteException::class.java) { journal.markAccepted(id, claim.attemptId) }
        dropFaultTrigger("receipt")
        assertEquals(claim, journal.getSubmission(id))
        assertEquals(1, journal.getOutboxState(id).numberOfSendAttempts)
        journal.markAccepted(id, claim.attemptId)
        assertThrows(IllegalStateException::class.java) { journal.markDiscardRequested(id, "stale") }
        journal.removeAcceptedSubmission(id, "stale")
        assertEquals(claim.copy(disposition = OutboxSubmission.Disposition.ACCEPTED), journal.getSubmission(id))
        assertNoTransport()
    }

    @Test
    fun failedDeliveryClaimRollsBackBeforeTransport() {
        val id = controller.queueMessageForSending(accountId, mail("Claim failure"), null)
        faultTrigger("claim", "INSERT", "outbox_submission")

        controller.sendPendingMessagesSynchronous(accountId)

        assertNoTransport()
        val repository = localStore.outboxStateRepository
        assertNull(repository.getSubmission(id))
        assertEquals(SendState.READY, repository.getOutboxState(id).sendState)
        assertEquals(0, repository.getOutboxState(id).numberOfSendAttempts)
    }

    @Test
    fun checkpointFailureStaysUnconfirmedAfterControllerRecreation() {
        val id = controller.queueMessageForSending(accountId, mail("Unconfirmed"), null)
        faultTrigger("checkpoint", "UPDATE", "outbox_submission")

        controller.sendPendingMessagesSynchronous(accountId)
        controller.stop()
        controller = createController(notifications)
        dropFaultTrigger("checkpoint")
        controller.sendPendingMessagesSynchronous(accountId)

        val repository = localStore.outboxStateRepository
        assertEquals(OutboxSubmission.Disposition.SUBMITTING, repository.getSubmission(id)?.disposition)
        assertEquals(SendState.ERROR, repository.getOutboxState(id).sendState)
        verify(backend, times(1)).sendMessage(any())
        verify(backend, never()).uploadMessage(any(), any())
    }

    @Test
    fun appendIntentFailureRollsBackSentMoveAndRecoveryDoesNotResubmit() {
        val sent = store.createFolders(listOf(CreateFolderInfo(
            serverId = "synthetic-sent", name = "Synthetic Sent", type = FolderType.SENT,
            settings = FolderSettings(25, true, false, false, false, false),
        ))).single()
        account = account.copy(sentFolderId = sent, isUploadSentMessages = true)
        whenever(backend.uploadMessage(any(), any())).thenThrow(MessagingException("Synthetic retryable append"))
        val id = controller.queueMessageForSending(accountId, mail("File once"), null)
        faultTrigger("append", "INSERT", "pending_commands")

        controller.sendPendingMessagesSynchronous(accountId)

        assertEquals(OutboxSubmission.Disposition.ACCEPTED, localStore.outboxStateRepository.getSubmission(id)?.disposition)
        assertEquals("File once", messageSubject(id))
        assertEquals(0L, count("pending_commands"))
        assertEquals(0, store.getMessageCount(sent))
        dropFaultTrigger("append")

        // A newly created controller must decide from durable state rather than remembered transport.
        controller.stop()
        controller = createController(notifications)
        controller.sendPendingMessagesSynchronous(accountId)
        controller.sendPendingMessagesSynchronous(accountId)

        assertEquals(1, store.getMessageCount(sent))
        assertEquals(1L, count("pending_commands"))
        assertNull(localStore.outboxStateRepository.getSubmission(id))
        verify(backend, times(1)).sendMessage(any())
    }

    @Test
    fun overlappingScansSubmitOneMessageAtMostOnce() {
        account = account.copy(isUploadSentMessages = false)
        controller.queueMessageForSending(accountId, mail("One owner"), null)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        doAnswer {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            null
        }.whenever(backend).sendMessage(any())
        val first = workers.submit { controller.sendPendingMessagesSynchronous(accountId) }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            controller.sendPendingMessagesSynchronous(accountId)
            verify(backend, times(1)).sendMessage(any())
        } finally {
            release.countDown()
            first.get(10, TimeUnit.SECONDS)
        }
        assertEquals(0L, count("outbox_submission"))
    }

    @Test
    fun definiteTransientRejectionRetriesOnlyThroughCommittedAttemptCap() {
        val id = controller.queueMessageForSending(accountId, mail("Definite rejection"), null)
        doThrow(DefiniteSubmissionFailureException("Synthetic pre-accept rejection", false))
            .whenever(backend).sendMessage(any())

        repeat(app.smallthings.email.legacy.LegacyMail.MAX_SEND_ATTEMPTS + 1) {
            controller.sendPendingMessagesSynchronous(accountId)
        }

        val repository = localStore.outboxStateRepository
        assertEquals(SendState.RETRIES_EXCEEDED, repository.getOutboxState(id).sendState)
        assertNull(repository.getSubmission(id))
        verify(backend, times(app.smallthings.email.legacy.LegacyMail.MAX_SEND_ATTEMPTS)).sendMessage(any())
    }

    @Test
    fun aReplacementControllerCannotMutateAnActiveOutboxRow() {
        account = account.copy(isUploadSentMessages = false)
        val id = controller.queueMessageForSending(accountId, mail("Owner must finish"), null)
        val folder = outboxManager.getOutboxFolderIdSync(accountId, false)
        val ref = kotlin.requireNotNull(localStore.getFolder(folder).getMessage(id)).makeMessageReference()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        doAnswer {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            null
        }.whenever(backend).sendMessage(any())
        val first = workers.submit { controller.sendPendingMessagesSynchronous(accountId) }
        val second = createController(notifications)
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            assertEquals(OutboxDeliveryStatus.SENDING, second.getOutboxDeliveryStatus(ref))

            val moved = CompletableFuture<OutboxDraftMoveResult>()
            second.moveToDraftsFolder(accountId, folder, listOf(ref), confirmUnconfirmed = true) {
                moved.complete(it)
            }
            assertEquals(OutboxDraftMoveResult.BUSY, moved.get(10, TimeUnit.SECONDS))
            assertEquals(0, store.getMessageCount(draftsFolderId))

            second.deleteMessage(ref)
            val deletionFinished = CountDownLatch(1)
            second.putBackground("synthetic delete barrier", null) { deletionFinished.countDown() }
            assertTrue(deletionFinished.await(10, TimeUnit.SECONDS))
            assertEquals("Owner must finish", messageSubject(id))
            assertFalse(second.isMessageSuppressed(kotlin.requireNotNull(localStore.getFolder(folder).getMessage(id))))
            verify(notifications).showSendFailedNotification(eq(accountId), argThat {
                this is OutboxDeliveryException && status == OutboxDeliveryStatus.SENDING
            })
            verify(backend, times(1)).sendMessage(any())
        } finally {
            release.countDown()
            first.get(10, TimeUnit.SECONDS)
            second.stop()
        }
    }

    @Test
    fun staleDeletionCannotRetireAReplacementUid() {
        val folderId = remoteDrafts()
        val id = remoteDraft(folderId, "keep this draft", "41")
        val folder = localStore.getFolder(folderId)
        val file = markDraftPartOnDisk(folderId, id)
        val stale = checkNotNull(folder.getMessage(id))
        localStore.database.execute(true) {
            it.execSQL("UPDATE messages SET uid='42' WHERE id=?", arrayOf(id))
        }
        assertThrows(MessagingException::class.java) { stale.delete() }
        assertEquals("keep this draft", messageSubject(id))
        assertEquals("synthetic part bytes", file.readText())
        assertNoTransport()
    }

    @Test
    fun ordinaryFolderClearKeepsAttachmentBytesUntilOuterCommit() {
        val folderId = remoteDrafts()
        val messageId = remoteDraft(folderId, "local clear fixture", "41")
        val folder = localStore.getFolder(folderId)
        val file = markDraftPartOnDisk(folderId, messageId)

        assertThrows(IllegalStateException::class.java) {
            localStore.database.execute<Unit>(true) {
                folder.clearAllMessages()
                assertEquals("synthetic part bytes", file.readText())
                error("Synthetic outer rollback")
            }
        }

        assertEquals("local clear fixture", messageSubject(messageId))
        assertEquals("synthetic part bytes", file.readText())
        assertEquals(25, store.getFolder(folderId) { it.visibleLimit })
        folder.clearAllMessages()
        localStore.database.execute(false) { db ->
            db.rawQuery("SELECT 1 FROM messages WHERE id = ?", arrayOf(messageId.toString())).use { cursor ->
                assertFalse(cursor.moveToFirst())
            }
        }
        assertFalse(file.exists())
        assertEquals(0, store.getFolder(folderId) { it.visibleLimit })
        assertNoTransport()
    }

    @Test
    fun ordinaryDeletedFlagKeepsAttachmentBytesUntilOuterCommit() {
        val folderId = remoteDrafts()
        val messageId = remoteDraft(folderId, "local delete fixture", "41")
        val folder = localStore.getFolder(folderId)
        val file = markDraftPartOnDisk(folderId, messageId)

        assertThrows(IllegalStateException::class.java) {
            localStore.database.execute<Unit>(true) {
                checkNotNull(folder.getMessage(messageId)).setFlag(Flag.DELETED, true)
                assertEquals("synthetic part bytes", file.readText())
                error("Synthetic outer rollback")
            }
        }

        assertEquals("local delete fixture", messageSubject(messageId))
        assertEquals("synthetic part bytes", file.readText())
        checkNotNull(folder.getMessage(messageId)).setFlag(Flag.DELETED, true)
        localStore.database.execute(false) { db ->
            db.rawQuery(
                "SELECT deleted, subject, message_part_id FROM messages WHERE id = ?",
                arrayOf(messageId.toString()),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
            }
        }
        assertFalse(file.exists())
        assertNoTransport()
    }

    private fun markDraftPartOnDisk(folderId: Long, messageId: Long): java.io.File {
        val partId = checkNotNull(localStore.getFolder(folderId).getMessage(messageId)).messagePartId
        val file = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory().resolve(partId.toString())
        file.parentFile!!.mkdirs()
        file.writeText("synthetic part bytes")
        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET data_location = 2 WHERE id = ?", arrayOf(partId))
        }
        return file
    }

    @Test
    fun acceptedDiscardResumesCleanupOnlyAfterPartialAttachmentUnlink() {
        account = account.copy(isUploadSentMessages = false)
        BinaryTempFileBody.setTempDirectory(RuntimeEnvironment.getApplication().cacheDir)
        val attachmentBody = BinaryTempFileBody("8bit").apply {
            outputStream.use { it.write(ByteArray(128 * 1024) { 0x41 }) }
        }
        val email = mail("Accepted discard").apply {
            MimeMessageHelper.setBody(this, MimeMultipart("synthetic-boundary").apply {
                addBodyPart(MimeBodyPart.create(TextBody("Synthetic text"), "text/plain"))
                addBodyPart(MimeBodyPart.create(attachmentBody, "application/octet-stream").apply {
                    setHeader("Content-Disposition", "attachment; filename=synthetic.bin")
                })
            })
        }
        val id = controller.queueMessageForSending(accountId, email, null)
        val attachments = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory()
        val attachment = checkNotNull(attachments.listFiles()).single()
        assertTrue(attachment.isFile)
        faultTrigger("discard", "DELETE", "messages")

        controller.sendPendingMessagesSynchronous(accountId)

        val receipt = localStore.outboxStateRepository.getSubmission(id)
        assertEquals(OutboxSubmission.Disposition.ACCEPTED, receipt?.disposition)
        assertEquals(true, receipt?.discardRequested)
        assertFalse("Attachment unlink must actually have occurred before the synthetic failure", attachment.exists())
        assertEquals("Accepted discard", messageSubject(id))

        // A new preference and controller cannot turn the already-started discard into Sent filing or transport use.
        dropFaultTrigger("discard")
        val sent = localStore.createLocalFolder("Synthetic local Sent", FolderType.SENT)
        account = account.copy(sentFolderId = sent, isUploadSentMessages = true)
        controller.stop()
        controller = createController(notifications)
        controller.sendPendingMessagesSynchronous(accountId)

        assertNull(localStore.outboxStateRepository.getSubmission(id))
        assertEquals(0, store.getMessageCount(sent))
        assertEquals(0L, count("outbox_state"))
        verify(backend, times(1)).sendMessage(any())
        verify(backend, never()).uploadMessage(any(), any())
    }

    @Test
    fun normalOpenAddsTheExtensionToAnExistingVersion92Store() {
        val existingAccountId = AccountIdFactory.create()
        val file = storageFiles.createStorageFilesProvider(existingAccountId).getDatabaseFile()
        check(file.parentFile?.isDirectory == true || file.parentFile?.mkdirs() == true)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schemas.createSchemaDefinition().initializeDatabase(db)
            db.execSQL("DROP TABLE outbox_submission")
            db.execSQL("INSERT INTO messages (id, subject) VALUES (42, 'Keep synthetic Outbox')")
            db.execSQL("INSERT INTO outbox_state (message_id, send_state) VALUES (42, 'ready')")
            assertEquals(92, db.version)
        }

        val reopened = localStores.getInstance(existingAccountId)
        assertEquals(SendState.READY, reopened.outboxStateRepository.getOutboxState(42L).sendState)
        assertNull(reopened.outboxStateRepository.getSubmission(42L))
        reopened.database.execute(false) { db ->
            assertEquals(92, db.version)
            db.rawQuery("SELECT subject FROM messages WHERE id = 42", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Keep synthetic Outbox", cursor.getString(0))
            }
        }
    }

    private fun faultTrigger(name: String, operation: String, table: String) {
        localStore.database.execute(true) { db ->
            db.execSQL("CREATE TRIGGER outbox_test_$name BEFORE $operation ON $table " +
                "BEGIN SELECT RAISE(ABORT, 'Synthetic Outbox write failure'); END")
        }
    }

    private fun dropFaultTrigger(name: String) {
        localStore.database.execute(true) { it.execSQL("DROP TRIGGER outbox_test_$name") }
    }

    @Test
    fun uploadCapableAccountSavesLocalOnlyDraftsInPlace() {
        controller.stop()
        whenever(backend.supportsUpload).thenReturn(true)

        val draft = kotlin.requireNotNull(controller.saveComposerDraft(accountId, draftMessage("first"), null, null, "one"))
        val uid = kotlin.requireNotNull(store.getMessageServerId(draft))
        assertEquals(draft, controller.saveComposerDraft(accountId, draftMessage("updated"), draft, null, "two"))

        assertEquals(uid, store.getMessageServerId(draft))
        val reopened = loadDraft(draft)
        assertEquals("updated", reopened.subject)
        assertEquals("Synthetic body: updated", reopened.body.inputStream.bufferedReader().use { it.readText().trimEnd() })
        assertEquals(listOf(draft), localStore.getFolder(draftsFolderId).messages.map { it.databaseId })
        assertTrue(localStore.pendingCommands.isEmpty())
        assertNoTransport()
    }

    @Test
    fun pendingUploadsFromOlderVersionsLeaveLocalOnlyDraftsIntact() {
        controller.stop()
        whenever(backend.supportsUpload).thenReturn(true)
        val previous = localDraft(draftsFolderId, "previous")
        val previousUid = kotlin.requireNotNull(store.getMessageServerId(previous))
        localStore.addPendingCommand(PendingAppend.create(draftsFolderId, previousUid))
        val current = draftReplacement(draftsFolderId, "current", previous, legacyPayload = true)
        val currentUid = kotlin.requireNotNull(store.getMessageServerId(current))

        controller.processPendingCommandsSynchronous(accountId)

        assertTrue(localStore.pendingCommands.isEmpty())
        assertEquals(currentUid, store.getMessageServerId(current))
        val reopened = loadDraft(current)
        assertEquals("current", reopened.subject)
        assertEquals("Synthetic body: current", reopened.body.inputStream.bufferedReader().use { it.readText().trimEnd() })
        assertFalse(reopened.isSet(Flag.DELETED))
        verify(backend, never()).findDraftByMessageId(any(), any())
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun draftReplacementRecoversAcceptedAppendBeforeLocalUidWrite() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old, legacyPayload = true)
        val localUid = kotlin.requireNotNull(store.getMessageServerId(new))
        val mailbox = fakeDraftMailbox("old" to "41")
        val listener = mock<MessagingListener>()
        controller.addListener(listener)
        var appendCalls = 0
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            appendCalls++
            val message = it.getArgument<Message>(1)
            assertEquals(draftIdentity("new"), message.messageId)
            assertEquals(localUid, message.uid)
            mailbox[draftIdentity("new")] = "42"
            message.uid = "42" // Real IMAP updates the supplied Message when APPENDUID is available.
            throw MessagingException("synthetic disconnection after append")
        }

        expectPendingDraftFailure()
        assertEquals(localUid, store.getMessageServerId(new))
        assertEquals("41", mailbox[draftIdentity("old")])
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        doAnswer {
            assertEquals("42", store.getMessageServerId(new))
            mailbox.remove(draftIdentity("old"))
            null
        }.whenever(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(1, appendCalls)
        assertEquals("42", store.getMessageServerId(new))
        assertEquals(0L, count("pending_commands"))
        verify(listener).messageUidChanged(accountId, folder, localUid, "42")
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")
    }

    @Test
    fun invalidDraftSuccessorCannotEraseThePredecessorOrClaimItsDebt() {
        val identity = draftIdentity("middle")
        val codec = PendingCommandSerializer.getInstance()
        val payload = codec.serialize(PendingReplace.create(2L, 43L, 42L, "local43", draftIdentity("latest"), identity))
        fun project(folder: Long, expected: String, old: Long) =
            PendingCommandSerializer.draftSuccessorV1(7L, payload, folder, 42L, expected, old, draftIdentity("old"))
        assertNull(project(3L, identity, 41L))
        assertNull(project(2L, draftIdentity("unrelated"), 41L))
        assertNull(project(2L, identity, 43L))
        val selected = codec.unserialize(7L, "replace", checkNotNull(project(2L, identity, 41L))) as PendingReplace
        assertEquals(7L, selected.databaseId)
        assertEquals(41L, selected.deleteMessageId)
        assertEquals(draftIdentity("old"), selected.deleteMessageIdentity)
        assertEquals(43L, selected.uploadMessageId)
        assertEquals(draftIdentity("latest"), selected.uploadMessageIdentity)
        assertNoTransport()
    }

    @Test
    fun supersededDraftCleanupDebtSurvivesLatestAppendFailure() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val middle = draftReplacement(folder, "middle", old)
        val newest = draftReplacement(folder, "newest", middle)
        val mailbox = fakeDraftMailbox("old" to "41")
        var latestAttempts = 0
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            val message = it.getArgument<Message>(1)
            assertEquals(draftIdentity("newest"), message.messageId)
            assertEquals("41", mailbox[draftIdentity("old")])
            latestAttempts++
            if (latestAttempts == 1) throw MessagingException("synthetic failure before append")
            mailbox[draftIdentity("newest")] = "43"
            "43"
        }

        expectPendingDraftFailure()
        val retained = localStore.pendingCommands.single() as PendingReplace
        assertEquals(newest, retained.uploadMessageId)
        assertEquals(old, retained.deleteMessageId)
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(2, latestAttempts)
        assertEquals("43", store.getMessageServerId(newest))
        assertEquals(0L, count("pending_commands"))
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")
    }

    @Test
    fun replayDoesNotAppendAgainWhenPreviousRemoteDeleteFails() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val mailbox = fakeDraftMailbox("old" to "41")
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            mailbox[draftIdentity("new")] = "42"
            "42"
        }
        var attempts = 0
        doAnswer {
            assertEquals("42", store.getMessageServerId(new))
            attempts++
            if (attempts == 1) throw MessagingException("synthetic remote delete failure")
            mailbox.remove(draftIdentity("old"))
            null
        }.whenever(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")

        expectPendingDraftFailure()
        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(2, attempts)
        verify(backend).uploadMessage(eq(DRAFT_SERVER_FOLDER), any())
        assertEquals(0L, count("pending_commands"))
    }

    @Test
    fun prepatchSupersededAppendReconcilesItsAcceptedRemoteDraft() {
        val folder = remoteDrafts()
        val first = localDraft(folder, "first")
        val firstUid = kotlin.requireNotNull(store.getMessageServerId(first))
        localStore.addPendingCommand(PendingAppend.create(folder, firstUid))
        val newest = draftReplacement(folder, "newest", first)
        localStore.getFolder(folder).getMessage(first)!!.delete() // prepatch tombstone cleared the payload
        val mailbox = fakeDraftMailbox("first" to "41")
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            val message = it.getArgument<Message>(1)
            assertEquals(draftIdentity("newest"), message.messageId)
            mailbox[draftIdentity("newest")] = "43"
            "43"
        }

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals("43", store.getMessageServerId(newest))
        assertEquals(0L, count("pending_commands"))
        verify(backend).uploadMessage(eq(DRAFT_SERVER_FOLDER), any())
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("first"), "41")
    }

    @Test
    fun unconfirmedDraftUploadRetainsLocalDraftAndRemotePredecessor() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val localUid = store.getMessageServerId(new)
        val mailbox = fakeDraftMailbox("old" to "41")

        expectPendingDraftFailure()
        expectPendingDraftFailure()

        assertEquals(localUid, store.getMessageServerId(new))
        assertEquals("41", mailbox[draftIdentity("old")])
        assertEquals(1L, count("pending_commands"))
        verify(backend).uploadMessage(eq(DRAFT_SERVER_FOLDER), any())
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())

        mailbox[draftIdentity("new")] = "42"
        controller.processPendingCommandsSynchronous(accountId)

        assertEquals("42", store.getMessageServerId(new))
        assertEquals(0L, count("pending_commands"))
        verify(backend).uploadMessage(eq(DRAFT_SERVER_FOLDER), any())
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")
    }

    @Test
    fun supersededDraftWithoutDurableSuccessorDoesNotUploadOrDelete() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val middle = draftReplacement(folder, "middle", old)
        localStore.getFolder(folder).getMessage(middle)!!.markDraftSuperseded()
        fakeDraftMailbox("old" to "41")

        expectPendingDraftFailure()

        assertEquals(1L, count("pending_commands"))
        verify(backend, never()).uploadMessage(any(), any())
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
    }

    @Test
    fun sqliteTransferFailureRetainsBothDraftReplacementCommands() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val middle = draftReplacement(folder, "middle", old)
        val newest = draftReplacement(folder, "newest", middle)
        val mailbox = fakeDraftMailbox("old" to "41")
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_draft_debt_transfer BEFORE UPDATE ON pending_commands " +
                "BEGIN SELECT RAISE(FAIL, 'synthetic debt transfer failure'); END")
        }
        try {
            expectPendingDraftFailure()
            assertEquals(2L, count("pending_commands"))
            verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
            assertNoTransport()
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_draft_debt_transfer") }
        }
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            val message = it.getArgument<Message>(1)
            assertEquals(draftIdentity("newest"), message.messageId)
            mailbox[draftIdentity("newest")] = "43"
            "43"
        }

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals("43", store.getMessageServerId(newest))
        assertEquals(0L, count("pending_commands"))
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")
    }

    @Test
    fun sqliteUidWriteFailureRetainsDraftReplayAndDoesNotAppendTwice() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val localUid = store.getMessageServerId(new)
        val mailbox = fakeDraftMailbox("old" to "41")
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            mailbox[draftIdentity("new")] = "42"
            "42"
        }
        localStore.database.execute(true) {
            it.execSQL("CREATE TRIGGER fail_draft_uid_write BEFORE UPDATE OF uid ON messages " +
                "BEGIN SELECT RAISE(FAIL, 'synthetic UID update failure'); END")
        }
        try {
            expectPendingDraftFailure()
            assertEquals(1L, count("pending_commands"))
            assertEquals(localUid, store.getMessageServerId(new))
            verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_draft_uid_write") }
        }

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(0L, count("pending_commands"))
        assertEquals("42", store.getMessageServerId(new))
        verify(backend).uploadMessage(eq(DRAFT_SERVER_FOLDER), any())
        verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("old"), "41")
    }

    @Test
    fun downloadedDraftUidCannotBeAssignedToASecondLocalRowDuringReplay() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val localUid = store.getMessageServerId(new)
        fakeDraftMailbox("old" to "41", "new" to "42")
        val downloaded = remoteDraft(folder, "new", "42")

        expectPendingDraftFailure()

        assertEquals(localUid, store.getMessageServerId(new))
        assertEquals("42", store.getMessageServerId(downloaded))
        assertEquals(1L, count("pending_commands"))
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun replacementDoesNotBindRemoteUidToChangedLocalRowAfterSearch() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val uid = kotlin.requireNotNull(store.getMessageServerId(new))
        val unrelatedUid = uid + "-unrelated"
        fakeDraftMailbox("old" to "41")
        whenever(backend.findDraftByMessageId(DRAFT_SERVER_FOLDER, draftIdentity("new"))).thenAnswer {
            // Simulate the same numeric row ID now referring to a different local revision.
            localStore.database.execute(true) {
                it.execSQL("UPDATE messages SET uid = ?, message_id = ? WHERE id = ?",
                    arrayOf<Any>(unrelatedUid, draftIdentity("unrelated"), new))
            }
            "42"
        }

        controller.processPendingCommandsSynchronous(accountId)
        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(unrelatedUid, store.getMessageServerId(new))
        assertEquals(0L, count("pending_commands"))
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun boundReplacementDoesNotRetargetReusedRowBeforeFirstReplay() {
        val folder = remoteDrafts()
        val old = remoteDraft(folder, "old", "41")
        val new = draftReplacement(folder, "new", old)
        val queued = localStore.pendingCommands.single() as PendingReplace
        val uid = kotlin.requireNotNull(store.getMessageServerId(new))
        assertEquals(uid, queued.uploadLocalUid)
        assertEquals(draftIdentity("new"), queued.uploadMessageIdentity)
        assertEquals(draftIdentity("old"), queued.deleteMessageIdentity)
        val unrelatedUid = uid + "-unrelated"
        localStore.database.execute(true) {
            it.execSQL("UPDATE messages SET uid = ?, message_id = ? WHERE id = ?",
                arrayOf<Any>(unrelatedUid, draftIdentity("unrelated"), new))
        }

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(unrelatedUid, store.getMessageServerId(new))
        assertEquals(0L, count("pending_commands"))
        verify(backend, never()).findDraftByMessageId(any(), any())
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        assertNoTransport()
    }

    @Test
    fun discardingAnOfflineDraftToTrashDoesNotBlockThePendingQueue() {
        val folder = remoteDrafts()
        val trash = localStore.createLocalFolder("Synthetic Trash", FolderType.TRASH)
        account = account.copy(trashFolderId = trash)
        val old = remoteDraft(folder, "old", "41")
        val discarded = draftReplacement(folder, "discarded", old)
        val discardedUid = kotlin.requireNotNull(store.getMessageServerId(discarded))
        val mailbox = fakeDraftMailbox("old" to "41")
        controller.runLocalMessageTransaction(accountId) {
            controller.applyLocalMessageAction(accountId, folder, discardedUid, MessagingController.LocalMessageAction.TRASH)
        }
        val placeholder = localStore.getFolder(folder).getMessage(discarded)!!
        assertTrue(placeholder.isSet(Flag.DELETED))
        assertTrue(placeholder.messagePartId <= 0)

        controller.processPendingCommandsSynchronous(accountId)

        assertEquals(0L, count("pending_commands"))
        assertEquals("41", mailbox[draftIdentity("old")])
        verify(backend, never()).findDraftByMessageId(any(), any())
        verify(backend, never()).deleteDraftIfIdentityMatches(any(), any(), any())
        assertNoTransport()
        assertEquals(listOf("discarded"), store.getMessages(
            "messages.folder_id = ?", arrayOf(trash.toString()), "messages.id",
        ) { it.subject })
    }

    @Test
    fun failedDraftReplacementQueueInsertRetainsPreviousDraftAndAttachmentFile() {
        val folder = remoteDrafts()
        val previous = remoteDraft(folder, "old", "41")
        val message = localStore.getFolder(folder).getMessage(previous)!!
        val file = AndroidStorageFilesProviderFactory(RuntimeEnvironment.getApplication())
            .createStorageFilesProvider(accountId).getAttachmentDirectory()
            .resolve(message.messagePartId.toString())
        file.parentFile!!.mkdirs()
        file.writeText("synthetic attachment bytes")
        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET data_location = 2 WHERE id = ?", arrayOf(message.messagePartId))
            it.execSQL("CREATE TRIGGER fail_draft_pending_insert BEFORE INSERT ON pending_commands " +
                "BEGIN SELECT RAISE(FAIL, 'synthetic draft pending command failure'); END")
        }
        whenever(backend.supportsUpload).thenReturn(true)
        try {
            try {
                controller.saveDraft(accountId, draftMessage("new"), previous, "new")
                fail("Saving a replacement without its pending command must fail")
            } catch (e: IllegalStateException) {
                assertEquals("Unable to enqueue pending command", e.message)
            }
            assertEquals("old", messageSubject(previous))
            assertEquals("synthetic attachment bytes", file.readText())
            assertEquals(0L, count("pending_commands"))
            assertNoTransport()
        } finally {
            localStore.database.execute(true) { it.execSQL("DROP TRIGGER fail_draft_pending_insert") }
        }
    }

    @Test
    fun draftSupersessionDuringAnInFlightAppendRetainsItsCleanupDependency() {
        val folder = remoteDrafts()
        val first = localDraft(folder, "first")
        localStore.addPendingCommand(PendingReplace.create(
            folder, first, 0L, store.getMessageServerId(first), draftIdentity("first"), null,
        ))
        val mailbox = fakeDraftMailbox()
        val enteredAppend = CountDownLatch(1)
        val finishAppend = CountDownLatch(1)
        whenever(backend.uploadMessage(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            val message = it.getArgument<Message>(1)
            val identity = kotlin.requireNotNull(message.messageId)
            val uid = when (identity) {
                draftIdentity("first") -> {
                    enteredAppend.countDown()
                    check(finishAppend.await(10, TimeUnit.SECONDS))
                    "41"
                }
                draftIdentity("newest") -> "42"
                else -> error("unexpected draft revision")
            }
            mailbox[identity] = uid
            uid
        }

        val running = workers.submit { controller.processPendingCommandsSynchronous(accountId) }
        try {
            assertTrue(enteredAppend.await(10, TimeUnit.SECONDS))
            val newest = draftReplacement(folder, "newest", first)
            finishAppend.countDown()
            running.get(10, TimeUnit.SECONDS)
            assertEquals("41", store.getMessageServerId(first))

            controller.processPendingCommandsSynchronous(accountId)

            assertEquals("42", store.getMessageServerId(newest))
            assertEquals(0L, count("pending_commands"))
            verify(backend).deleteDraftIfIdentityMatches(DRAFT_SERVER_FOLDER, draftIdentity("first"), "41")
        } finally {
            finishAppend.countDown()
            if (!running.isDone) running.cancel(true)
        }
    }

    @Test
    fun failedDownloadedAttachmentWriteReportsFailureAndCanBeRetried() {
        val folderId = remoteDrafts()
        val id = remoteDraft(folderId, "Synthetic attachment", "51")
        val folder = localStore.getFolder(folderId)
        val message = checkNotNull(folder.getMessage(id))
        val root = message.messagePartId
        val destination = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory().resolve(root.toString())
        assertTrue(destination.mkdirs())
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET server_extra = '1', data_location = 0, data = NULL WHERE id = ?", arrayOf(root))
        }
        val result = CompletableFuture<Boolean>()
        val part = downloadedAttachment(65)
        controller.loadAttachment(accountId, message, part, object : SimpleMessagingListener() {
            override fun loadAttachmentFinished(accountId: AccountId?, message: Message?, part: Part?) {
                result.complete(true)
            }
            override fun loadAttachmentFailed(accountId: AccountId?, message: Message?, part: Part?, reason: String?) {
                result.complete(false)
            }
        })
        assertFalse(result.get(10, TimeUnit.SECONDS))
        assertEquals(0, localStore.database.execute(false) { db ->
            db.rawQuery("SELECT data_location FROM message_parts WHERE id = ?", arrayOf(root.toString())).use {
                check(it.moveToFirst())
                it.getInt(0)
            }
        })
        assertTrue(destination.delete())
        folder.addPartToMessage(message, downloadedAttachment(65))
        assertArrayEquals(ByteArray(20 * 1024) { 65 }, destination.readBytes())
        assertNoTransport()
    }

    @Test
    fun staleEnvelopeAndMismatchedAttachmentOwnerCannotExposeCachedBytes() {
        val folderId = remoteDrafts()
        val id = remoteDraft(folderId, "Synthetic body", "74")
        val folder = localStore.getFolder(folderId)
        val stale = checkNotNull(folder.getReaderMessage("74"))
        val part = stale.messagePartId.toString()
        assertNotNull(localStore.getAttachmentInfo(part))
        localStore.database.execute(true) {
            it.execSQL("UPDATE messages SET uid = '75' WHERE id = ?", arrayOf(id))
        }
        assertFalse(folder.fetchReaderBody(stale))
        assertNull(stale.body)
        localStore.database.execute(true) {
            it.execSQL("UPDATE messages SET account_id = 'different-owner' WHERE id = ?", arrayOf(id))
        }
        assertNull(localStore.getAttachmentInfo(part))
        val bytes = java.io.ByteArrayOutputStream()
        assertThrows(java.io.IOException::class.java) { localStore.writeAttachmentDataToOutputStream(part, bytes) }
        assertEquals(0, bytes.size())
        assertNoTransport()
    }

    @Test
    fun nestedMissingInlineDataIsNotAnEmptyStoredPart() {
        val folderId = remoteDrafts()
        val uid = "restore-nested"
        val raw = listOf(
            "MIME-Version: 1.0", "Content-Type: multipart/mixed; boundary=alt", "",
            "--alt", "Content-Type: text/plain", "", "Content", "--alt--", "",
        ).joinToString("\r\n")
        val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
        val root = checkNotNull(localStore.getFolder(folderId).getMessage(uid)).messagePartId
        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET data_location=1, data=NULL WHERE parent=?", arrayOf(root))
        }
        assertThrows(MessagingException::class.java) { controller.loadMessage(accountId, folderId, uid) }
        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET data=zeroblob(0) WHERE parent=?", arrayOf(root))
        }
        val body = controller.loadMessage(accountId, folderId, uid).body as app.smallthings.email.legacy.mail.Multipart
        checkNotNull(body.getBodyPart(0).body).inputStream.use { assertEquals(-1, it.read()) }
        assertNoTransport()
    }

    @Test
    fun nestedAttachmentCannotReopenAChangedFileWhileStreaming() {
        val folderId = remoteDrafts()
        val uid = "leased-attachment"
        val raw = listOf(
            "MIME-Version: 1.0", "Content-Type: multipart/mixed; boundary=alt", "",
            "--alt", "Content-Type: text/plain", "", "Content", "--alt--", "",
        ).joinToString("\r\n")
        val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
        store.saveRemoteMessage(folderId, uid, saveData.createSaveMessageData(message, MessageDownloadState.FULL, uid))
        val root = checkNotNull(localStore.getFolder(folderId).getMessage(uid)).messagePartId
        val leaf = localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET data_location=2, data=NULL WHERE parent=?", arrayOf(root))
            db.rawQuery("SELECT id FROM message_parts WHERE parent=?", arrayOf(root.toString())).use {
                check(it.moveToFirst())
                it.getLong(0)
            }
        }
        val file = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory().resolve(leaf.toString())
        file.parentFile!!.mkdirs()
        file.writeText("original")
        var changed = false
        val bytes = object : java.io.ByteArrayOutputStream() {
            override fun flush() {
                if (changed) return
                assertFalse(localStore.database.isInTransactionOnCurrentThread())
                localStore.database.execute(true) {
                    it.execSQL("UPDATE message_parts SET data_location=2 WHERE id=?", arrayOf(leaf))
                    file.writeText("replacement")
                }
                changed = true
            }
        }
        assertThrows(java.io.IOException::class.java) {
            localStore.writeAttachmentDataToOutputStream(root.toString(), bytes)
        }
        assertTrue(changed)
        assertFalse(bytes.toString("UTF-8").contains("replacement"))
        assertNoTransport()
    }

    @Test
    fun rollbackRemovesOnlyTheInstalledReplacementEvenThoughThePartRowSurvives() {
        val folderId = remoteDrafts()
        val id = remoteDraft(folderId, "Synthetic missing part", "53")
        val folder = localStore.getFolder(folderId)
        val message = checkNotNull(folder.getMessage(id))
        val root = message.messagePartId
        val file = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory().resolve(root.toString())
        file.parentFile!!.mkdirs()
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET server_extra='1', data_location=2, data=NULL WHERE id=?", arrayOf(root))
        }
        fun abort(swapped: Boolean) {
            assertThrows(IllegalStateException::class.java) {
                localStore.database.execute<Unit>(true) {
                    folder.addPartToMessage(message, downloadedAttachment(68))
                    assertArrayEquals(ByteArray(20 * 1024) { 68 }, file.readBytes())
                    if (swapped) {
                        assertTrue(file.delete())
                        file.writeText("unrelated inode")
                    }
                    error("Synthetic outer rollback")
                }
            }
        }
        localStore.database.executeReadSnapshot(true) {
            assertThrows(MessagingException::class.java) { folder.addPartToMessage(message, downloadedAttachment(67)) }
        }
        assertFalse(file.exists())
        abort(false)
        assertFalse(file.exists())
        abort(true)
        assertEquals("unrelated inode", file.readText())
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET data_location=0 WHERE id=?", arrayOf(root))
        }
        assertThrows(MessagingException::class.java) { folder.addPartToMessage(message, downloadedAttachment(69)) }
        assertEquals("unrelated inode", file.readText())
        assertTrue(file.delete())
        folder.addPartToMessage(message, downloadedAttachment(70))
        assertArrayEquals(ByteArray(20 * 1024) { 70 }, file.readBytes())
        assertNoTransport()
    }

    @Test
    fun duplicateAndStaleDownloadsPreserveTheCurrentAttachment() {
        val folderId = remoteDrafts()
        val id = remoteDraft(folderId, "Synthetic duplicate", "52")
        val folder = localStore.getFolder(folderId)
        val message = checkNotNull(folder.getMessage(id))
        val root = message.messagePartId
        val file = storageFiles.createStorageFilesProvider(accountId).getAttachmentDirectory().resolve(root.toString())
        file.parentFile!!.mkdirs()
        file.writeText("original")
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET server_extra = '1', data_location = 2, data = NULL WHERE id = ?", arrayOf(root))
        }
        assertThrows(IllegalStateException::class.java) {
            localStore.database.execute<Unit>(true) {
                folder.addPartToMessage(message, downloadedAttachment(66))
                error("Synthetic outer rollback")
            }
        }
        assertEquals("original", file.readText())
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET uid = 'different' WHERE id = ?", arrayOf(id))
        }
        assertThrows(MessagingException::class.java) { folder.addPartToMessage(message, downloadedAttachment(67)) }
        assertEquals("original", file.readText())
        assertNoTransport()
    }

    @Test
    fun storageRetirementSupportsOrdinaryAttachmentAndMessageRefetch() {
        val folderId = store.createFolders(listOf(CreateFolderInfo(serverId = "test-inbox", name = "Test inbox",
            type = FolderType.REGULAR, settings = FolderSettings(25, true, false, false, false, false)))).single()
        store.setFolderExtraNumber(folderId, "imapUidValidity", 15L)
        val folder = localStore.getFolder(folderId)
        val files = storageFiles.createStorageFilesProvider(accountId)
        val owner = app.smallthings.email.legacy.storage.messages.ManagedMailParts(localStore.database, files) { account }
        store.saveRemoteMessage(folderId, "18", saveData.createSaveMessageData(mail("Original text"), MessageDownloadState.FULL))
        val original = checkNotNull(folder.getMessage("18"))
        val selected = owner.item(owner.batch(0,100).single { it.id == original.messagePartId })
        assertTrue(owner.remove(app.smallthings.email.legacy.ui.settings.general.StorageCategory.OFFLINE_MESSAGES, selected.id) { true })
        val missing = checkNotNull(folder.getMessage("18"))
        assertFalse(missing.isSet(Flag.X_DOWNLOADED_FULL))
        assertFalse(missing.isSet(Flag.X_DOWNLOADED_PARTIAL))
        doAnswer {
            store.saveRemoteMessage(folderId, "18", saveData.createSaveMessageData(mail("Downloaded text"), MessageDownloadState.FULL))
            null
        }.whenever(backend).downloadMessage(any(), eq("test-inbox"), eq("18"))
        val completed = CompletableFuture<Unit>()
        controller.loadMessageRemotePartial(accountId, folderId, "18", object : SimpleMessagingListener() {
            override fun loadMessageRemoteFinished(accountId: AccountId?, folderId: Long, uid: String?) {
                completed.complete(Unit)
            }
            override fun loadMessageRemoteFailed(accountId: AccountId?, folderId: Long, uid: String?, error: Throwable?) {
                completed.completeExceptionally(error ?: IllegalStateException("Synthetic fetch failed"))
            }
        })
        completed.get(10, TimeUnit.SECONDS)
        verify(backend).downloadMessage(any(), eq("test-inbox"), eq("18"))
        val downloaded = checkNotNull(folder.getMessage("18"))
        assertTrue(downloaded.isSet(Flag.X_DOWNLOADED_FULL))
        assertEquals(original.databaseId, downloaded.databaseId)
        val partId = downloaded.messagePartId
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE message_parts SET server_extra='1',display_name='sample.bin', mime_type='application/octet-stream' WHERE id=?",arrayOf(partId))
        }
        val copy = owner.item(owner.batch(0,100).single { it.id == partId })
        assertTrue(owner.remove(app.smallthings.email.legacy.ui.settings.general.StorageCategory.ATTACHMENTS,copy.id) { true })
        assertTrue(checkNotNull(folder.getMessage("18")).isSet(Flag.X_DOWNLOADED_FULL))
        folder.addPartToMessage(downloaded, downloadedAttachment(65))
        assertArrayEquals(ByteArray(20 * 1024) { 65 },files.getAttachmentDirectory().resolve(partId.toString()).readBytes())
        assertFalse(owner.remove(app.smallthings.email.legacy.ui.settings.general.StorageCategory.ATTACHMENTS,copy.id) { true })
        verify(backend, never()).deleteMessages(any(), any())
        assertNoTransport()
    }

    private fun downloadedAttachment(value: Byte): MimeBodyPart {
        BinaryTempFileBody.setTempDirectory(RuntimeEnvironment.getApplication().cacheDir)
        val body = BinaryTempFileBody("7bit").apply {
            outputStream.use { it.write(ByteArray(20 * 1024) { value }) }
        }
        return MimeBodyPart.create(body, "application/octet-stream").apply {
            serverExtra = "1"
            setHeader("Content-Transfer-Encoding", "7bit")
        }
    }

    @Test
    fun attachmentSourceRejectsMissingDataButAllowsAnEmptyStoredBody() {
        val bytes = java.io.ByteArrayOutputStream()
        assertThrows(java.io.IOException::class.java) {
            localStore.writeAttachmentDataToOutputStream("9000000", bytes)
        }

        val folderId = remoteDrafts()
        val messageId = remoteDraft(folderId, "Attachment availability fixture", "83")
        val message = checkNotNull(localStore.getFolder(folderId).getMessage(messageId))
        val partId = message.messagePartId
        val missingBody = 0
        val storedInDatabase = 1
        for (location in listOf(missingBody, storedInDatabase)) {
            localStore.database.execute(true) {
                it.execSQL(
                    "UPDATE message_parts SET data_location = ?, data = NULL WHERE id = ?",
                    arrayOf<Any>(location, partId),
                )
            }
            assertThrows(java.io.IOException::class.java) {
                localStore.writeAttachmentDataToOutputStream(partId.toString(), bytes)
            }
            assertEquals(0, bytes.size())
        }

        localStore.database.execute(true) {
            it.execSQL("UPDATE message_parts SET data = ? WHERE id = ?", arrayOf<Any>(byteArrayOf(), partId))
        }
        localStore.writeAttachmentDataToOutputStream(partId.toString(), bytes)
        assertEquals(0, bytes.size())
        assertNoTransport()
    }

    private fun remoteDrafts(): Long {
        val folder = store.createFolders(listOf(CreateFolderInfo(
            serverId = DRAFT_SERVER_FOLDER,
            name = "Synthetic remote Drafts",
            type = FolderType.DRAFTS,
            settings = FolderSettings(25, true, false, false, false, false),
        ))).single()
        store.setFolderExtraNumber(folder, "imapUidValidity", 1L)
        account = account.copy(draftsFolderId = folder)
        return folder
    }

    private fun remoteDraft(folder: Long, subject: String, uid: String): Long {
        val mail = draftMessage(subject)
        store.saveRemoteMessage(folder, uid, saveData.createSaveMessageData(mail, MessageDownloadState.FULL, subject))
        return localStore.getFolder(folder).getMessage(uid)!!.databaseId
    }

    private fun localDraft(folder: Long, subject: String): Long {
        val mail = draftMessage(subject)
        return store.saveLocalMessage(folder, saveData.createSaveMessageData(mail, MessageDownloadState.FULL, subject))
    }

    private fun draftReplacement(
        folder: Long,
        subject: String,
        previous: Long,
        legacyPayload: Boolean = false,
    ): Long {
        val replacement = localDraft(folder, subject)
        val predecessor = localStore.getFolder(folder).getMessage(previous)!!
        predecessor.markDraftSuperseded()
        val command = if (legacyPayload) {
            val data = "{\"folderId\":" + folder + ",\"uploadMessageId\":" + replacement +
                ",\"deleteMessageId\":" + previous + "}"
            (PendingCommandSerializer.getInstance().unserialize(0L, "replace", data) as PendingReplace).also {
                assertNull(it.uploadLocalUid)
                assertNull(it.uploadMessageIdentity)
                assertNull(it.deleteMessageIdentity)
            }
        } else {
            PendingReplace.create(
                folder, replacement, previous, store.getMessageServerId(replacement), draftIdentity(subject),
                predecessor.messageId,
            )
        }
        localStore.addPendingCommand(command)
        return replacement
    }

    private fun fakeDraftMailbox(vararg drafts: Pair<String, String>): MutableMap<String, String> {
        val mailbox = drafts.associate { (subject, uid) -> draftIdentity(subject) to uid }.toMutableMap()
        whenever(backend.findDraftByMessageId(eq(DRAFT_SERVER_FOLDER), any())).thenAnswer {
            mailbox[it.getArgument<String>(1)]
        }
        whenever(backend.confirmDraftUpload(eq(DRAFT_SERVER_FOLDER), any(), anyOrNull())).thenAnswer {
            mailbox[it.getArgument<String>(1)]
        }
        return mailbox
    }

    private fun expectPendingDraftFailure() {
        try {
            controller.processPendingCommandsSynchronous(accountId)
            fail("Pending draft should remain retryable")
        } catch (_: MessagingException) {
            // This error is expected to leave the pending intent durable.
        }
    }

    private fun draftIdentity(subject: String): String = "<$subject@example.test>"

    private fun draftMessage(subject: String): MimeMessage = mail(subject).apply {
        setMessageId(draftIdentity(subject))
        setFlag(Flag.DRAFT, true)
    }

    private fun createController(notificationController: NotificationController): MessagingController =
        MessagingController(
            RuntimeEnvironment.getApplication(), notificationController, notificationStrategy, localStores, backends, stores, saveData,
            deleteDecider, FakeLocalMessageUidPrefixProvider(), emptyList(),
            FeatureFlagProvider { FeatureFlagResult.Disabled }, TestLogger(), TestLogger(),
            mock(), outboxManager, accounts,
        )

    private fun boundedTransaction(action: () -> Unit) {
        val result = workers.submit<Unit> { controller.runLocalMessageTransaction(accountId, action) }
        try {
            result.get(10, TimeUnit.SECONDS)
        } finally {
            // Interrupt runBlocking on regression so teardown can release the outer SQLite lock.
            if (!result.isDone) result.cancel(true)
        }
    }

    private fun saveDraft(subject: String, existingId: Long? = null): Long =
        kotlin.requireNotNull(controller.saveDraft(accountId, mail(subject).apply { setFlag(Flag.DRAFT, true) }, existingId, subject))

    private fun loadDraft(id: Long) = controller.loadMessage(
        accountId, draftsFolderId, kotlin.requireNotNull(store.getMessageServerId(id)),
    )

    private fun mail(title: String): MimeMessage = MimeMessage().apply {
        subject = title
        setFrom(Address("sender@example.test"))
        setHeader("To", AddressHeaderBuilder.createHeaderValue(arrayOf(Address("recipient@example.test"))))
        MimeMessageHelper.setBody(this, TextBody("Synthetic body: $title"))
        setHeader("Content-Type", "text/plain; charset=utf-8")
        setHeader("Content-Transfer-Encoding", "quoted-printable")
    }

    private fun messageSubject(id: Long): String? = store.getMessages(
        "messages.id = ?", arrayOf(id.toString()), "messages.id",
    ) { it.subject }.single()

    private fun count(table: String): Long = localStore.database.execute(false) { db ->
        // Table names are fixed test constants; no application or remote input is interpolated.
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }

    private fun assertNoTransport() {
        verify(backend, never()).sendMessage(any())
        verify(backend, never()).uploadMessage(any(), any())
    }

    private class RejectSyntheticCommit : RuntimeException()
}
