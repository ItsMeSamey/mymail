package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingCommand
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveAndMarkAsRead
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingMoveOrCopy
import app.smallthings.email.legacy.core.StubLocalDeleteOperationDecider
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageListCache
import app.smallthings.email.legacy.notification.NotificationController
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class HomeMailSynchronizerTest {
    private val first = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = 10)
    private val second = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = 20)
    private val controller = mock<MessagingController>()
    private val mail = HomeMailSynchronizer(
        FakeLegacyAccountManager(listOf(first, second)), FakeOutboxFolderManager(), controller,
    )

    @Test
    fun selectedAccountRefreshRequestsItsPolicyAndCurrentFolderOncePerPull() {
        val results = mutableListOf<Boolean>()
        val finished = argumentCaptor<(Boolean) -> Unit>()
        fun pull() = mail.synchronize(setOf(first.id), null, mapOf(first.id to 12L), null) { results += it }

        pull()
        verify(controller).synchronizeAccountForManualRefresh(eq(first.id), eq(12L), isNull(), finished.capture())
        finished.lastValue(false)
        pull()
        verify(controller, times(2)).synchronizeAccountForManualRefresh(eq(first.id), eq(12L), isNull(), finished.capture())
        finished.lastValue(true)
        verify(controller, times(2)).sendPendingMessages(first.id, null)
        verifyNoMoreInteractions(controller)
        assertThat(results).containsExactly(false, true)
    }

    @Test
    fun unifiedPullFinishesAfterEveryParticipatingAccountAndReportsPartialFailure() {
        val results = mutableListOf<Boolean>()
        val finished = argumentCaptor<(Boolean) -> Unit>()
        mail.synchronize(setOf(first.id, second.id), FolderRole.SENT, mapOf(first.id to 10L, second.id to 20L), null) {
            results += it
        }

        verify(controller).synchronizeAccountForManualRefresh(eq(first.id), eq(10L), isNull(), finished.capture())
        verify(controller).synchronizeAccountForManualRefresh(eq(second.id), eq(20L), isNull(), finished.capture())
        verify(controller).sendPendingMessages(first.id, null)
        verify(controller).sendPendingMessages(second.id, null)
        verifyNoMoreInteractions(controller)
        finished.lastValue(false)
        finished.lastValue(true)
        assertThat(results).isEmpty()
        finished.firstValue(true)
        finished.firstValue(false)
        assertThat(results).containsExactly(false)
    }

    @Test
    fun aggregateCanCompleteBeforeSynchronizeReturns() {
        val order = mutableListOf<String>()
        doAnswer { invocation ->
            val id = invocation.getArgument<AccountId>(0)
            val finished = invocation.getArgument<(Boolean) -> Unit>(3)
            order += if (id == first.id) "first" else "second"
            finished(id == first.id)
            finished(id != first.id) // A duplicate slot must not revise or repeat the terminal.
            null
        }.whenever(controller).synchronizeAccountForManualRefresh(any(), any(), isNull(), any())

        mail.synchronize(setOf(first.id, second.id), FolderRole.SENT, mapOf(first.id to 10L, second.id to 20L), null) {
            order += "completed:$it"
        }
        order += "returned"

        assertThat(order).containsExactly("first", "second", "completed:false", "returned")
    }

    @Test
    fun unifiedPullExcludesChangedRoleMappingsAndAccountsOutsideTheDisplayedScope() {
        val results = mutableListOf<Boolean>()
        mail.synchronize(setOf(first.id), FolderRole.SENT, mapOf(first.id to 99L, second.id to 20L), null) {
            results += it
        }
        verifyNoInteractions(controller)
        assertThat(results).containsExactly(true)
    }

    @Test
    fun accountMailboxWithoutAnExplicitFolderUsesOnlyConfiguredPolicy() {
        mail.synchronize(setOf(second.id), null, emptyMap(), null) {}
        verify(controller).synchronizeAccountForManualRefresh(eq(second.id), isNull(), isNull(), any())
        verify(controller).sendPendingMessages(second.id, null)
        verifyNoMoreInteractions(controller)
    }
}

class MessagingControllerDeleteScopeTest : LegacyMailRobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private val account = FakeLegacyAccount.create(accountId)
    private val accounts = mock<LegacyAccountManager>()
    private val backend = mock<Backend>()
    private val backends = mock<BackendManager> { on { getBackend(accountId) } doReturn backend }
    private val store = mock<LocalStore>()
    private val stores = mock<LocalStoreProvider> { on { getInstance(accountId) } doReturn store }
    private val messages = mock<ListenableMessageStore>()
    private val messageStores = mock<MessageStoreManager> { on { getMessageStore(accountId) } doReturn messages }
    private val deleteMode = mock<LocalDeleteOperationDecider>()
    private val controller = MessagingController(
        RuntimeEnvironment.getApplication(), mock(), mock(), stores, backends, messageStores, mock(), deleteMode,
        FakeLocalMessageUidPrefixProvider(), emptyList(), { FeatureFlagResult.Disabled }, TestLogger(), TestLogger(),
        FakeNotificationManager(
            emitOnSend = { error("Unexpected notification") },
            emitOnDismissNotification = { error("Unexpected notification dismissal") },
            emitOnDismissId = { error("Unexpected notification dismissal") },
        ),
        FakeOutboxFolderManager(OUTBOX), accounts,
    )

    @After
    fun stopController() = controller.stop()

    @Test
    fun `configured drafts folder change never deletes a different message sharing the server UID`() {
        val newDrafts = folder(NEW_DRAFTS)
        whenever(accounts.findById(accountId)).thenReturn(account.copy(draftsFolderId = NEW_DRAFTS))
        whenever(messages.getMessageServerId(17L)).thenReturn("9")
        val differentDraft = message(newDrafts, 29L, "9")
        val unrelatedReference = MessageReference(accountId, NEW_DRAFTS, "9")
        whenever(newDrafts.getMessagesByReference(listOf(unrelatedReference))).thenReturn(listOf(differentDraft))
        whenever(newDrafts.getMessageUidById(17L)).thenReturn(null)

        controller.deleteDraftSkippingTrashFolder(accountId, 17L)
        controller.deleteDraft(accountId, 17L)
        drain()

        verify(newDrafts, never()).getMessagesByReference(any())
        verify(store, never()).addPendingCommand(any())
    }

    @Test
    fun `removed configured drafts folder leaves the draft and remote queue alone`() {
        val removed = folder(NEW_DRAFTS)
        whenever(accounts.findById(accountId)).thenReturn(account.copy(draftsFolderId = NEW_DRAFTS))
        whenever(removed.getMessageUidById(17L)).thenThrow(MessagingException("Folder not found", true))

        controller.deleteDraftSkippingTrashFolder(accountId, 17L)
        controller.deleteDraft(accountId, 17L)
        drain()

        verify(removed, never()).getMessagesByReference(any())
        verify(messages, never()).getMessageServerId(any())
        verify(store, never()).addPendingCommand(any())
    }

    @Test
    fun `immediate Outbox delete releases list suppression and creates no remote command`() {
        val outbox = folder(OUTBOX)
        val queued = message(outbox, 23L, "FAKE-outbox")
        val reference = queued.makeMessageReference()
        whenever(accounts.findById(accountId)).thenReturn(account.copy(trashFolderId = null))
        whenever(deleteMode.isDeleteImmediately(accountId, OUTBOX)).thenReturn(true)
        whenever(backend.supportsUpload).thenReturn(true)
        whenever(outbox.getMessagesByReference(listOf(reference))).thenReturn(listOf(queued))

        controller.deleteMessage(reference)
        drain()

        verify(outbox).destroyMessages(listOf(queued))
        assertFalse(MessageListCache.getCache(accountId).isMessageHidden(23L, OUTBOX))
        verify(store, never()).addPendingCommand(any())
    }

    @Test
    fun `moving a local Outbox message to remote Trash still queues its append`() {
        val outbox = folder(OUTBOX)
        folder(TRASH)
        val queued = message(outbox, 23L, "FAKE-outbox")
        val reference = queued.makeMessageReference()
        whenever(accounts.findById(accountId)).thenReturn(account.copy(trashFolderId = TRASH))
        whenever(backend.supportsUpload).thenReturn(true)
        whenever(outbox.getMessagesByReference(listOf(reference))).thenReturn(listOf(queued))
        whenever(messages.moveMessages(listOf(23L), TRASH)).thenReturn(mapOf(23L to 43L))
        whenever(messages.getMessageServerIds(any<Collection<Long>>())).thenReturn(mapOf(43L to "FAKE-trash"))

        controller.deleteMessage(reference)
        drain()

        val command = argumentCaptor<PendingCommand>()
        verify(store).addPendingCommand(command.capture())
        val append = command.firstValue as MessagingControllerCommands.PendingAppend
        assertEquals(TRASH, append.folderId)
        assertEquals("FAKE-trash", append.uid)
        assertFalse(MessageListCache.getCache(accountId).isMessageHidden(23L, OUTBOX))
    }

    @Test
    fun `trash selection moves all local rows and queues only server UIDs`() = assertMixedTrash(false)

    @Test
    fun `trash and mark read queues only server UIDs`() = assertMixedTrash(true)

    private fun assertMixedTrash(markAsRead: Boolean) {
        val source = folder(INBOX)
        folder(TRASH)
        val remote = message(source, 31L, "9")
        val local = message(source, 32L, "FAKE-draft")
        val selected = listOf(remote.makeMessageReference(), local.makeMessageReference())
        whenever(accounts.findById(accountId)).thenReturn(
            account.copy(trashFolderId = TRASH, deletePolicy = DeletePolicy.ON_DELETE, isMarkMessageAsReadOnDelete = markAsRead),
        )
        whenever(source.getMessagesByReference(selected)).thenReturn(listOf(remote, local))
        whenever(backend.supportsTrashFolder).thenReturn(true)
        whenever(messages.moveMessages(listOf(31L, 32L), TRASH)).thenReturn(mapOf(31L to 41L, 32L to 42L))
        whenever(messages.getMessageServerIds(any<Collection<Long>>())).thenReturn(mapOf(41L to "FAKE-a", 42L to "FAKE-b"))

        controller.deleteMessages(selected)
        drain()

        verify(messages).moveMessages(listOf(31L, 32L), TRASH)
        val command = argumentCaptor<PendingCommand>()
        verify(store).addPendingCommand(command.capture())
        val mapping = if (markAsRead) {
            (command.firstValue as PendingMoveAndMarkAsRead).newUidMap
        } else {
            (command.firstValue as PendingMoveOrCopy).newUidMap
        }
        assertEquals(mapOf("9" to "FAKE-a"), mapping)
        assertFalse(MessageListCache.getCache(accountId).isMessageHidden(32L, INBOX))
    }

    private fun folder(id: Long): LocalFolder {
        val folder = mock<LocalFolder> { on { databaseId } doReturn id }
        whenever(store.getFolder(id)).thenReturn(folder)
        return folder
    }

    private fun message(source: LocalFolder, id: Long, uid: String): LocalMessage {
        val reference = MessageReference(accountId, source.databaseId, uid)
        return mock {
            on { databaseId } doReturn id
            on { folder } doReturn source
            on { this.uid } doReturn uid
            on { makeMessageReference() } doReturn reference
        }
    }

    private fun drain() {
        val done = CountDownLatch(1)
        controller.putBackground("await delete", null) { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    private companion object {
        const val INBOX = 1L
        const val OUTBOX = 2L
        const val TRASH = 3L
        const val NEW_DRAFTS = 4L
    }
}

class MessagingControllerRemovedAccountTest : LegacyMailRobolectricTest() {
    private val removedAccountId = AccountIdFactory.create()
    private val accountManager = FakeLegacyAccountManager()

    private val testSubject = MessagingController(
        RuntimeEnvironment.getApplication(),
        mock(),
        mock(),
        mock(),
        BackendManager(backendFactories = emptyMap(), accountManager = accountManager),
        mock(),
        mock(),
        StubLocalDeleteOperationDecider(),
        FakeLocalMessageUidPrefixProvider(),
        emptyList(),
        { FeatureFlagResult.Disabled },
        TestLogger(),
        TestLogger(),
        FakeNotificationManager(
            emitOnSend = { error("Unexpected notification") },
            emitOnDismissNotification = { error("Unexpected notification dismissal") },
            emitOnDismissId = { error("Unexpected notification dismissal") },
        ),
        FakeOutboxFolderManager(OUTBOX_FOLDER_ID),
        accountManager,
    )

    @After
    fun tearDown() {
        testSubject.stop()
    }

    @Test
    fun `capability checks should return false for a removed account`() {
        assertThat(testSubject.isMoveCapable(removedAccountId)).isFalse()
        assertThat(testSubject.isCopyCapable(removedAccountId)).isFalse()
        assertThat(testSubject.isPushCapable(removedAccountId)).isFalse()
        assertThat(testSubject.supportsExpunge(removedAccountId)).isFalse()
    }

    private companion object {
        const val OUTBOX_FOLDER_ID = 1L
    }
}

class NotificationOperationsTest {
    private val firstAccount = createAccount(inboxFolderId = 10, spamFolderId = 12)
    private val secondAccount = createAccount(inboxFolderId = 20, spamFolderId = null)
    private val accountWithoutInbox = createAccount(inboxFolderId = null, spamFolderId = 32)

    private val selectors = mutableMapOf<AccountId, (List<MessageReference>) -> List<MessageReference>>()
    private val notificationController = mock<NotificationController> {
        on { clearNewMailNotifications(any(), any<(List<MessageReference>) -> List<MessageReference>>()) } doAnswer {
            selectors[it.getArgument(0)] = it.getArgument(1)
        }
    }

    private val testSubject = NotificationOperations(
        notificationController = notificationController,
        accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount, accountWithoutInbox)),
        outboxFolderManager = FakeOutboxFolderManager(),
    )

    @Test
    fun `clearing the unified inbox should clear notifications of each account's inbox only`() {
        // Act
        testSubject.clearNotifications(LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX))

        // Assert
        assertThat(selectors.keys).isEqualTo(setOf(firstAccount.id, secondAccount.id))
        val firstAccountMessages = listOf(firstAccount.message(folderId = 10), firstAccount.message(folderId = 11))
        assertThat(selectors.getValue(firstAccount.id)(firstAccountMessages))
            .containsExactly(firstAccount.message(folderId = 10))
        val secondAccountMessages = listOf(secondAccount.message(folderId = 10), secondAccount.message(folderId = 20))
        assertThat(selectors.getValue(secondAccount.id)(secondAccountMessages))
            .containsExactly(secondAccount.message(folderId = 20))
    }

    @Test
    fun `clearing a unified folder should clear notifications of each account's folder with that role only`() {
        // Act
        testSubject.clearNotifications(LocalMessageSearch.createUnifiedSearch(FolderRole.SPAM))

        // Assert
        assertThat(selectors.keys).isEqualTo(setOf(firstAccount.id, accountWithoutInbox.id))
        val firstAccountMessages = listOf(firstAccount.message(folderId = 10), firstAccount.message(folderId = 12))
        assertThat(selectors.getValue(firstAccount.id)(firstAccountMessages))
            .containsExactly(firstAccount.message(folderId = 12))
        val otherAccountMessages = listOf(accountWithoutInbox.message(folderId = 32))
        assertThat(selectors.getValue(accountWithoutInbox.id)(otherAccountMessages))
            .containsExactly(accountWithoutInbox.message(folderId = 32))
    }

    private fun createAccount(inboxFolderId: Long?, spamFolderId: Long?) =
        FakeLegacyAccount.create(id = AccountIdFactory.create())
            .copy(inboxFolderId = inboxFolderId, spamFolderId = spamFolderId)

    private fun LegacyAccount.message(folderId: Long) = MessageReference(id, folderId, uid = "uid-$folderId")
}
