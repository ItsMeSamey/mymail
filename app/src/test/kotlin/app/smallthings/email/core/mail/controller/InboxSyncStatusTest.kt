package app.smallthings.email.legacy.controller

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationManager
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.imap.ImapBackendPusher
import app.smallthings.email.legacy.backend.imap.ImapPushConfigProvider
import app.smallthings.email.legacy.controller.push.AccountBackendPusherCallback
import app.smallthings.email.legacy.core.StubLocalDeleteOperationDecider
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.power.WakeLock
import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import assertk.assertions.single
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment

class InboxSyncStatusTest {
    @Test
    fun partialProjectionCannotHideTheNextBusyStateOrStaleFooter() {
        val paint = InboxSyncPaint()
        val idle = InboxSyncStatus.Frame(sequence = 1)
        val partial = InboxSyncStatus.Frame(sequence = 2, busy = true, folderBusy = true)
        val next = InboxSyncStatus.Frame(sequence = 3, busy = true, folderBusy = false, completed = 2, total = 4)

        paint.complete(idle)
        assertThat(paint.begin()).isEqualTo(idle)
        // The partial frame updated the footer, but ownership changed before toolbar publication.
        var footerBusy = partial.folderBusy
        var toolbarBusy = idle.busy
        val previous = paint.begin()
        assertThat(previous).isNull()
        if (previous?.folderBusy != next.folderBusy) footerBusy = next.folderBusy
        if (previous?.busy != next.busy) toolbarBusy = next.busy
        assertThat(footerBusy).isFalse()
        assertThat(toolbarBusy).isTrue()
        paint.complete(next)
        assertThat(paint.begin()).isEqualTo(next)
    }

    @Test
    fun returningOwnerRepaintsUnchangedBusyFrameOnlyUntilItIsAppliedAgain() {
        val paint = InboxSyncPaint()
        val current = InboxSyncStatus.Frame(sequence = 2, busy = true, folderBusy = true, completed = 1, total = 4)
        val oldOwner = paint.ownerRevision
        paint.complete(current)

        // The Activity cleared its progress fields, but mailbox work did not publish another frame.
        val returningOwner = paint.resetOwner()
        assertThat(returningOwner > oldOwner).isTrue()
        assertThat(paint.begin()).isNull()
        paint.complete(current)

        // A collector applying the frame before the posted replay prevents painting it twice.
        assertThat(paint.begin()).isEqualTo(current)
        paint.complete(current)
        assertThat(paint.resetOwner() > returningOwner).isTrue()
    }

    @Test
    fun terminalRetiresOnlyItsOwnWorkAndKeepsTheNewerFolderReading() {
        val account = AccountIdFactory.create()
        val mailbox = InboxSyncStatus.Mailbox(account, 7)
        val status = InboxSyncStatus()
        val old = status.work(mailbox)
        val newer = status.work(mailbox)
        val unrelated = status.work(InboxSyncStatus.Mailbox(account, 9))
        old.start()
        old.progress(1, 4)
        val watched = status.observe(setOf(account), setOf(7), mailbox)
        assertThat(watched.frames.value.completed).isEqualTo(1)
        newer.start()
        newer.progress(5, 7)
        old.finish()
        val stillBusy = watched.frames.value
        assertThat(stillBusy.busy && stillBusy.folderBusy).isTrue()
        assertThat(stillBusy.completed to stillBusy.total).isEqualTo(5 to 7)
        old.finish()
        old.progress(4, 4)
        unrelated.start()
        unrelated.finish()
        assertThat(watched.frames.value).isEqualTo(stillBusy)

        newer.finish()
        assertThat(watched.frames.value.busy).isFalse()
        assertThat(watched.frames.value.folderBusy).isFalse()
        assertThat(watched.frames.value.completed).isEqualTo(0)
        newer.start()
        assertThat(watched.frames.value.busy).isFalse()
    }

    @Test
    fun scopedCompletionSurvivesConflation() {
        val account = AccountIdFactory.create()
        val mailbox = InboxSyncStatus.Mailbox(account, 7)
        val status = InboxSyncStatus()
        val watched = status.observe(setOf(account), setOf(7), mailbox)
        val worker = status.work(mailbox)
        worker.start()
        worker.finish()
        val frame = watched.frames.value  // There was no read of the START frame.
        assertThat(frame.busy).isFalse()
        assertThat(frame.settled > 0).isTrue()

        watched.close()
        val nextView = status.observe(setOf(account), setOf(7), mailbox)
        assertThat(nextView.frames.value.settled).isEqualTo(0)
        val next = status.work(mailbox)
        next.finish() // A backend can exit before issuing its start callback.
        assertThat(nextView.frames.value.settled > 0).isTrue()
        assertThat(watched.frames.value).isEqualTo(frame)
    }
}

class MessagingControllerRefreshFolderListTest : LegacyMailRobolectricTest() {
    private val account = FakeLegacyAccount.create()
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    private var onRefreshFolderList: () -> String? = { null }
    private val backend = mock<Backend> {
        on { refreshFolderList() } doAnswer { onRefreshFolderList() }
    }
    private val backendManager = BackendManager(
        backendFactories = mapOf(
            Protocols.IMAP to object : BackendFactory {
                override fun createBackend(accountId: AccountId): Backend = backend
            },
        ),
        accountManager = accountManager,
    )

    private val store = mock<ListenableMessageStore>()
    private val messageStores = mock<MessageStoreManager> {
        on { getMessageStore(account.id) } doReturn store
    }

    private val testSubject = MessagingController(
        RuntimeEnvironment.getApplication(),
        mock(),
        mock(),
        mock(),
        backendManager,
        messageStores,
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
    fun `refreshFolderListSynchronous should keep account changes made during the refresh`() {
        // Arrange
        onRefreshFolderList = {
            // Simulates SpecialFolderUpdater saving special folders while the folder list is refreshed
            accountManager.replace(account.copy(inboxFolderId = INBOX_FOLDER_ID, trashFolderId = TRASH_FOLDER_ID))
            NEW_FOLDER_PATH_DELIMITER
        }

        // Act
        testSubject.refreshFolderListSynchronous(account.id)

        // Assert
        assertThat(accountManager.savedAccounts).single().all {
            prop(LegacyAccount::inboxFolderId).isEqualTo(INBOX_FOLDER_ID)
            prop(LegacyAccount::trashFolderId).isEqualTo(TRASH_FOLDER_ID)
            prop(LegacyAccount::folderPathDelimiter).isEqualTo(NEW_FOLDER_PATH_DELIMITER)
        }
    }

    @Test
    fun disablingPushReleasesWakeLockWhileMailboxQueueIsBlocked() {
        Log.logger = TestLogger()
        val allowController = CountDownLatch(1)
        val enteredMailboxSync = CountDownLatch(1)
        val released = CountDownLatch(1)
        val folder = "synthetic-folder"
        whenever(store.getFolderId(folder)).thenAnswer {
            enteredMailboxSync.countDown()
            INBOX_FOLDER_ID
        }
        val wakeLock = mock<WakeLock> {
            on { release() } doAnswer { released.countDown() }
        }
        val power = mock<PowerManager> { on { newWakeLock(any()) } doReturn wakeLock }
        val pusher = ImapBackendPusher(
            imapStore = mock(),
            powerManager = power,
            idleRefreshManager = mock(),
            pushConfigProvider = object : ImapPushConfigProvider {
                override val maxPushFoldersFlow = flowOf(1)
                override val idleRefreshMinutesFlow = flowOf(15)
            },
            callback = AccountBackendPusherCallback(testSubject, mock(), account.id, TestLogger()),
            accountName = "Synthetic",
            backgroundDispatcher = Dispatchers.Unconfined,
        )

        testSubject.putBackground("hold controller", null) { allowController.await() }
        try {
            pusher.start()
            pusher.updateFolders(listOf(folder))
            assertThat(enteredMailboxSync.await(5, TimeUnit.SECONDS), "Pusher entered mailbox synchronization").isTrue()
            pusher.stop()
            assertThat(released.await(2, TimeUnit.SECONDS), "Retired push released the wake lock").isTrue()
        } finally {
            allowController.countDown()
            pusher.stop()
        }
    }

    private companion object {
        const val OUTBOX_FOLDER_ID = 1L
        const val INBOX_FOLDER_ID = 42L
        const val TRASH_FOLDER_ID = 43L
        const val NEW_FOLDER_PATH_DELIMITER = "."
    }
}
