package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.legacy.notification.NewMailNotificationController
import app.smallthings.email.legacy.notification.NewMailNotificationManager
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.cache.TimeLimitedCache
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.legacy.fixture.SqliteUidPrefix as FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.mailstore.folder.DefaultOutboxFolderManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.legacy.fixture.SqliteTestAccounts as FakeLegacyAccount
import app.smallthings.email.legacy.fixture.SqliteControllerEnvironment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.RunWith
import org.koin.core.component.KoinComponent
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SendState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.koin.core.component.inject
import org.mockito.kotlin.*

/**
 * Real production controller + LocalStore + MessageStore + SQLite fixture.
 * Backend transport is a mock; these tests NEVER schedule delivery or access a server.
 * Unlike MCP's mocked admission tests, this verifies actual nested transaction behavior.
 */
@RunWith(AndroidJUnit4::class)
class MessagingControllerLocalTransactionTest : KoinComponent {
    private lateinit var environment: SqliteControllerEnvironment
    private lateinit var controller: MessagingController
    private val saveData: SaveMessageDataCreator by inject()
    private lateinit var outboxManager: DefaultOutboxFolderManager
    private val messageLists: MessageListRepository by inject()
    private val notifications = mock<NotificationController>()
    private val stores: MessageStoreManager by inject()
    private val localStores: LocalStoreProvider by inject()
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
        environment = SqliteControllerEnvironment(InstrumentationRegistry.getInstrumentation().targetContext)
        environment.start()
        account = FakeLegacyAccount.create(id = accountId).copy(isFinishedSetup = true)
        whenever(accounts.findById(accountId)).thenAnswer { account }
        whenever(accounts.findAll()).thenAnswer { listOf(account) }
        whenever(backends.getBackend(accountId)).thenReturn(backend)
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
        // The environment supplies real storage; only notification and transport collaborators are doubles.
        controller = createController(notifications)
    }

    @After
    fun tearDown() {
        observeEditor.set(false)
        workers.shutdownNow()
        check(workers.awaitTermination(10, TimeUnit.SECONDS)) { "Synthetic editor did not stop" }
        if (::controller.isInitialized) controller.stop()
        if (::environment.isInitialized) environment.close(accountId, if (::localStore.isInitialized) localStore else null)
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
        val previousUid = "41"
        val previous = mail("Previous draft").apply {
            setMessageId("<previous-draft@example.test>")
            setFlag(Flag.DRAFT, true)
        }
        store.saveRemoteMessage(
            draftsFolderId, previousUid, saveData.createSaveMessageData(previous, MessageDownloadState.FULL, "Previous draft"),
        )
        val predecessor = kotlin.requireNotNull(localStore.getFolder(draftsFolderId).getMessage(previousUid)).databaseId
        val source = mail("Source").apply {
            setMessageId("<source-draft@example.test>")
            setFlag(Flag.DRAFT, true)
        }
        val draft = kotlin.requireNotNull(controller.saveComposerDraft(accountId, source, null, null, "source generation"))
        val uploadUid = kotlin.requireNotNull(store.getMessageServerId(draft))
        val action = controller.prepareComposerSend(accountId, "send", "editor", draft, "source generation")
        assertTrue(controller.queueComposerSend(accountId, action.id, action.session, mail("Outgoing"), null))
        localStore.database.execute(true) { db ->
            db.execSQL("UPDATE messages SET uid = ? WHERE id = ?", arrayOf<Any>("acknowledged-server-uid", draft))
        }
        localStore.addPendingCommand(
            MessagingControllerCommands.PendingReplace.create(
                draftsFolderId, draft, predecessor, uploadUid, source.messageId, loadDraft(predecessor).messageId,
            ),
        )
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
            assertEquals("Trash would permanently delete this message", exception.message)
        }
        verify(deleteDecider).isDeleteImmediately(accountId, spam)
        assertEquals(listOf(spam),
            store.getMessages("1 = 1", emptyArray(), "messages.id") { it.folderId })
        assertEquals(pendingBefore, count("pending_commands"))
        assertEquals("Retain synthetic spam", messageSubject(sourceId))
        assertNoTransport()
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
            mock(), mock(), mock(), mock(), newMailController, TestLogger(),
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

    private fun createController(notificationController: NotificationController): MessagingController =
        MessagingController(
            environment.context, notificationController, mock(), localStores, backends, stores, saveData,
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
