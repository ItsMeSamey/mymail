package app.smallthings.email.legacy.controller;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import android.content.Context;
import android.database.sqlite.SQLiteDatabaseLockedException;
import android.database.sqlite.SQLiteDiskIOException;
import android.database.sqlite.SQLiteTableLockedException;

import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingCommand;
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingSetFlag;

import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore;
import app.smallthings.email.legacy.FakeLegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccount;
import app.smallthings.email.core.android.account.LegacyAccountManager;
import app.smallthings.email.core.featureflag.FeatureFlagProvider;
import app.smallthings.email.core.featureflag.FeatureFlagResult.Disabled;
import app.smallthings.email.core.featureflag.FeatureFlagResult.Enabled;
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey;
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification;
import app.smallthings.email.feature.notification.api.content.Notification;
import org.mockito.ArgumentCaptor;
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener;
import app.smallthings.email.compat.legacy.message.controller.MessageReference;
import app.smallthings.email.legacy.LegacyMail;
import app.smallthings.email.legacy.LegacyMailRobolectricTest;
import app.smallthings.email.legacy.backend.BackendManager;
import app.smallthings.email.legacy.backend.api.Backend;
import app.smallthings.email.legacy.backend.api.SyncConfig;
import app.smallthings.email.core.android.account.Expunge;
import app.smallthings.email.legacy.mail.AuthenticationFailedException;
import app.smallthings.email.legacy.mail.AuthType;
import app.smallthings.email.legacy.mail.ConnectionSecurity;
import app.smallthings.email.legacy.mail.ServerSettings;
import app.smallthings.email.legacy.mail.CertificateChainException;
import app.smallthings.email.legacy.mail.CertificateValidationException;
import app.smallthings.email.core.common.mail.Flag;
import app.smallthings.email.core.common.exception.MessagingException;
import app.smallthings.email.legacy.mailstore.LocalFolder;
import app.smallthings.email.legacy.mailstore.LocalMessage;
import app.smallthings.email.legacy.mailstore.LocalStore;
import app.smallthings.email.legacy.mailstore.LocalStoreProvider;
import app.smallthings.email.legacy.mailstore.MessageListCache;
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager;
import app.smallthings.email.legacy.mailstore.OutboxState;
import app.smallthings.email.legacy.mailstore.OutboxSubmission;
import app.smallthings.email.legacy.mailstore.OutboxStateRepository;
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator;
import app.smallthings.email.legacy.mailstore.SendState;
import app.smallthings.email.legacy.notification.NotificationController;
import app.smallthings.email.legacy.notification.NotificationStrategy;
import net.thunderbird.components.core.logging.Logger;
import net.thunderbird.components.core.outcome.Outcome;
import app.smallthings.email.feature.account.AccountId;
import app.smallthings.email.feature.account.AccountIdFactory;
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider;
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager;
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider;
import app.smallthings.email.feature.notification.api.NotificationManager;
import app.smallthings.email.feature.notification.testing.fake.FakeInAppOnlyNotification;
import app.smallthings.email.feature.notification.testing.fake.FakeNotificationManager;
import app.smallthings.email.legacy.core.StubLocalDeleteOperationDecider;
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider;
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import app.smallthings.email.legacy.backend.api.MailboxSearchResult;
import app.smallthings.email.legacy.backend.api.SearchPage;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowLog;

import static java.util.Collections.emptyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;


@SuppressWarnings("unchecked")
public class MessagingControllerTest extends LegacyMailRobolectricTest {
    private static final long FOLDER_ID = 23;
    private static final String FOLDER_NAME = "Folder";
    private static final long SENT_FOLDER_ID = 10;
    private static final int MAXIMUM_SMALL_MESSAGE_SIZE = 1000;

    private MessagingController controller;

    private AccountId accountId;
    private LegacyAccount account;
    @Mock
    private BackendManager backendManager;
    @Mock
    private Backend backend;
    @Mock
    private LocalStoreProvider localStoreProvider;
    @Mock
    private MessageStoreManager messageStoreManager;
    @Mock
    private SaveMessageDataCreator saveMessageDataCreator;
    @Mock
    private SimpleMessagingListener listener;
    @Mock
    private LocalFolder localFolder;
    @Mock
    private LocalFolder sentFolder;
    @Mock
    private LocalStore localStore;
    @Mock
    private NotificationController notificationController;
    @Mock
    private NotificationStrategy notificationStrategy;

    private Context appContext;
    private Set<Flag> reqFlags;
    private Set<Flag> forbiddenFlags;

    private List<String> remoteMessages;
    @Mock
    private LocalMessage localNewMessage1;
    @Mock
    private LocalMessage localNewMessage2;
    @Mock
    private LocalMessage localMessageToSend1;

    private LegacyAccountManager accountManager;
    private FeatureFlagProvider featureFlagProvider;
    private NotificationManager notificationManager;
    private boolean inAppAuthenticationNotifications;

    @Mock
    private Logger syncLogger;

    @Before
    public void setUp() throws MessagingException {
        ShadowLog.stream = System.out;
        MockitoAnnotations.initMocks(this);
        appContext = RuntimeEnvironment.getApplication();

        final LocalDeleteOperationDecider noOpLocalDeleteOperationDecider = new StubLocalDeleteOperationDecider();
        final LocalMessageUidPrefixProvider fakeLocalMessageUidPrefixProvider = new FakeLocalMessageUidPrefixProvider();
        featureFlagProvider = key -> inAppAuthenticationNotifications &&
            key.equals(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS) ? Enabled.INSTANCE : Disabled.INSTANCE;

        notificationManager = spy(new FakeNotificationManager(
            notification -> Outcome.Companion.success(new FakeInAppOnlyNotification()),
            notification -> Outcome.Companion.success(new FakeInAppOnlyNotification()),
            id -> Outcome.Companion.success(new FakeInAppOnlyNotification())
        ));

        final OutboxFolderManager fakeOutboxFolderManager = new FakeOutboxFolderManager(FOLDER_ID);
        accountId = AccountIdFactory.INSTANCE.create();
        accountManager = mock(LegacyAccountManager.class);


        controller = new MessagingController(
            appContext,
            notificationController,
            notificationStrategy,
            localStoreProvider,
            backendManager,
            messageStoreManager,
            saveMessageDataCreator,
            noOpLocalDeleteOperationDecider,
            fakeLocalMessageUidPrefixProvider,
            Collections.<ControllerExtension>emptyList(),
            featureFlagProvider,
            syncLogger,
            syncLogger,
            notificationManager,
            fakeOutboxFolderManager,
            accountManager
        );

        configureAccount();
        configureBackendManager();
        configureLocalStore();
    }

    @Test
    public void pendingFlagsSurviveTransientFolderLookupAndReplayInOrder() throws Exception {
        List<String> uids = Collections.singletonList("42");
        PendingSetFlag first = PendingSetFlag.create(FOLDER_ID, true, Flag.SEEN, uids);
        PendingSetFlag next = PendingSetFlag.create(FOLDER_ID, false, Flag.SEEN, uids);
        for (PendingSetFlag command : Arrays.asList(first, next)) {
            command.sourceServerId = FOLDER_NAME;
            command.mailboxScope = new IncomingMailboxScope(account);
            command.uidValidity = 1L;
        }
        Backend replay = mock(Backend.class);
        when(backendManager.getReplayBackend(account)).thenReturn(replay);
        when(replay.forUidValidity(1L, null)).thenReturn(backend);
        List<PendingCommand> pending = new ArrayList<>(Arrays.asList(first, next));
        when(localStore.getPendingCommands()).thenAnswer(invocation -> new ArrayList<>(pending));
        doAnswer(invocation -> {
            pending.remove((PendingCommand) invocation.getArgument(0));
            return null;
        }).when(localStore).removePendingCommand(any());

        ListenableMessageStore store = mock(ListenableMessageStore.class);
        when(messageStoreManager.getMessageStore(accountId)).thenReturn(store);
        when(store.getFolderExtraNumber(FOLDER_ID, "imapUidValidity")).thenReturn(1L);
        when(store.getFolderServerId(FOLDER_ID))
            .thenThrow(new SQLiteDatabaseLockedException(), new SQLiteTableLockedException(), new SQLiteDiskIOException())
            .thenReturn(FOLDER_NAME);

        for (int attempt = 0; attempt < 3; attempt++) {
            MessagingException failure = assertThrows(MessagingException.class,
                () -> controller.processPendingCommandsSynchronous(accountId));
            assertFalse(failure.isPermanentFailure());
            assertEquals(Arrays.asList(first, next), pending);
            verifyNoMoreInteractions(backend);
        }

        controller.processPendingCommandsSynchronous(accountId);
        controller.processPendingCommandsSynchronous(accountId);
        InOrder order = inOrder(backend);
        order.verify(backend).setFlag(FOLDER_NAME, uids, Flag.SEEN, true);
        order.verify(backend).setFlag(FOLDER_NAME, uids, Flag.SEEN, false);
        verifyNoMoreInteractions(backend);
        assertTrue(pending.isEmpty());
    }

    @Test
    public void ordinaryMetadataAndFullLoadShareAdmissionButKeepTheirFetchScopes() throws Exception {
        LocalMessage message = mock(LocalMessage.class);
        when(message.getDatabaseId()).thenReturn(12L);
        when(localFolder.getMessage("uid")).thenReturn(message);

        org.junit.Assert.assertSame(message, controller.loadMessageMetadata(accountId, FOLDER_ID, "uid"));
        org.junit.Assert.assertSame(message, controller.loadMessage(accountId, FOLDER_ID, "uid"));

        InOrder order = inOrder(localFolder);
        order.verify(localFolder).open();
        order.verify(localFolder).getMessage("uid");
        order.verify(localFolder).fetchResolvedMessage(message, false);
        order.verify(localFolder).open();
        order.verify(localFolder).getMessage("uid");
        order.verify(localFolder).fetchResolvedMessage(message, true);
        verify(localFolder, never()).getReaderMessage("uid");
    }

    @Test
    public void secondStaleInlineBodyKeepsTheExistingErrorEvenIfOwnerCloses() throws Exception {
        LocalMessage first = mock(LocalMessage.class);
        LocalMessage second = mock(LocalMessage.class);
        when(first.getDatabaseId()).thenReturn(12L);
        when(second.getDatabaseId()).thenReturn(12L);
        when(localFolder.getReaderMessage("uid")).thenReturn(first, second);
        when(localFolder.fetchReaderBody(first)).thenReturn(false);
        java.util.concurrent.atomic.AtomicBoolean owner = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(localFolder.fetchReaderBody(second)).thenAnswer(invocation -> {
            owner.set(false);
            return false;
        });

        MessagingException failure = org.junit.Assert.assertThrows(MessagingException.class,
                () -> controller.loadSelectedReaderMessage(accountId, FOLDER_ID, "uid", owner::get));
        assertEquals("Selected message changed during both reads", failure.getMessage());
        verify(localFolder, org.mockito.Mockito.times(2)).getReaderMessage("uid");
        verify(localFolder, never()).getMessage("uid");
    }

    @Test
    public void selectedInlineReadRetriesOnceAndReturnsOnlyTheVerifiedAttempt() throws Exception {
        LocalMessage first = mock(LocalMessage.class);
        LocalMessage next = mock(LocalMessage.class);
        when(first.getDatabaseId()).thenReturn(12L);
        when(next.getDatabaseId()).thenReturn(12L);
        when(localFolder.getReaderMessage("uid")).thenReturn(first, next);
        when(localFolder.fetchReaderBody(first)).thenReturn(false);
        when(localFolder.fetchReaderBody(next)).thenReturn(true);

        org.junit.Assert.assertSame(next, controller.loadSelectedReaderMessage(accountId, FOLDER_ID, "uid", () -> true));
        verify(localFolder, org.mockito.Mockito.times(2)).getReaderMessage("uid");
    }

    @Test
    public void selectedInlineReadDoesNotRetryWhenItsOwnerCloses() throws Exception {
        LocalMessage first = mock(LocalMessage.class);
        when(first.getDatabaseId()).thenReturn(12L);
        when(localFolder.getReaderMessage("uid")).thenReturn(first);
        java.util.concurrent.atomic.AtomicBoolean owner = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(localFolder.fetchReaderBody(first)).thenAnswer(invocation -> {
            owner.set(false);
            return false;
        });

        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException.class,
                () -> controller.loadSelectedReaderMessage(accountId, FOLDER_ID, "uid", owner::get));
        verify(localFolder).getReaderMessage("uid");
    }

    @Test
    public void selectedInlineReadFailsAfterTwoChangesWithoutUnverifiedFallback() throws Exception {
        LocalMessage message = mock(LocalMessage.class);
        when(message.getDatabaseId()).thenReturn(12L);
        when(localFolder.getReaderMessage("uid")).thenReturn(message);
        when(localFolder.fetchReaderBody(message)).thenReturn(false);

        org.junit.Assert.assertThrows(MessagingException.class,
                () -> controller.loadSelectedReaderMessage(accountId, FOLDER_ID, "uid", () -> true));
        verify(localFolder, org.mockito.Mockito.times(2)).getReaderMessage("uid");
        verify(localFolder, never()).getMessage("uid");
    }

    @Test
    public void selectedReadErrorsPropagateWithoutRepeatingOrReturningAPartialMessage() throws Exception {
        LocalMessage message = mock(LocalMessage.class);
        when(message.getDatabaseId()).thenReturn(12L);
        when(localFolder.getReaderMessage("uid")).thenReturn(message);
        when(localFolder.fetchReaderBody(message)).thenThrow(new MessagingException("read failed"));

        org.junit.Assert.assertThrows(MessagingException.class,
                () -> controller.loadSelectedReaderMessage(accountId, FOLDER_ID, "uid", () -> true));
        verify(localFolder).getReaderMessage("uid");
    }

    @After
    public void tearDown() throws Exception {
        controller.stop();
        autoClose();
    }

    @Test
    public void openingUnreadMessage_marksOnlyThatMessageRead() throws MessagingException {
        LegacyAccount legacyAccount = mock(LegacyAccount.class);
        when(legacyAccount.getId()).thenReturn(accountId);
        when(accountManager.findById(accountId)).thenReturn(legacyAccount);
        when(localNewMessage1.getDatabaseId()).thenReturn(41L);
        when(localNewMessage1.makeMessageReference()).thenReturn(new MessageReference(accountId, FOLDER_ID, "41"));

        controller.markMessageAsOpened(accountId, localNewMessage1);

        verify(localNewMessage1).setFlagInternal(Flag.SEEN, true);
        verify(localStore, timeout(3000)).setFlag(Collections.singletonList(41L), Flag.SEEN, true);
        verify(localStore, never()).setFlagForThreads(ArgumentMatchers.anyList(), eq(Flag.SEEN), eq(true));
    }

    @Test
    public void failedLocalFlagWriteSkipsRemoteAndNotificationSideEffects() throws Exception {
        List<Long> ids = Collections.singletonList(41L);
        doThrow(new MessagingException("test write failure")).when(localStore).setFlag(ids, Flag.SEEN, true);
        doThrow(new MessagingException("test write failure")).when(localStore).setFlagForThreads(ids, Flag.SEEN, true);
        controller.addListener(listener);
        controller.setFlag(accountId, ids, Flag.SEEN, true);
        controller.setFlagForThreads(accountId, ids, Flag.SEEN, true);
        CountDownLatch drained = new CountDownLatch(1);
        controller.putBackground("drain", null, drained::countDown);
        assertTrue(drained.await(10, TimeUnit.SECONDS));

        verify(localStore).setFlag(ids, Flag.SEEN, true);
        verify(localStore).setFlagForThreads(ids, Flag.SEEN, true);
        verify(localStore, never()).notifyChange();
        verify(notificationController, never()).removeNewMailNotification(eq(accountId), ArgumentMatchers.any());
        verify(localStore, never()).addPendingCommand(ArgumentMatchers.any());
        verify(listener, never()).folderStatusChanged(eq(accountId), ArgumentMatchers.anyLong());
        assertTrue(MessageListCache.getCache(accountId).isEmpty());
    }

    @Test
    public void rejectedFlagEnqueueReleasesBothOptimisticCacheEntries() {
        MessagingController rejecting = spy(controller);
        doThrow(new IllegalStateException("queue unavailable")).when(rejecting)
                .putBackground(anyString(), ArgumentMatchers.isNull(), ArgumentMatchers.any(Runnable.class));
        List<Long> ids = Collections.singletonList(41L);
        org.junit.Assert.assertThrows(IllegalStateException.class, () -> rejecting.setFlag(accountId, ids, Flag.SEEN, true));
        org.junit.Assert.assertThrows(IllegalStateException.class, () -> rejecting.setFlagForThreads(accountId, ids, Flag.SEEN, true));
        assertTrue(MessageListCache.getCache(accountId).isEmpty());
    }

    @Test
    public void manualUnreadAfterOpen_preservesLatestReadStateUntilBothWritesComplete() throws Exception {
        long id = 41L;
        List<Long> ids = Collections.singletonList(id);
        when(localNewMessage1.getDatabaseId()).thenReturn(id);
        when(localNewMessage1.makeMessageReference()).thenReturn(new MessageReference(accountId, FOLDER_ID, "41"));
        MessageListCache cache = MessageListCache.getCache(accountId);

        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch allowRead = new CountDownLatch(1);
        CountDownLatch unreadStarted = new CountDownLatch(1);
        CountDownLatch allowUnread = new CountDownLatch(1);
        CountDownLatch drained = new CountDownLatch(1);
        doAnswer(call -> {
            readStarted.countDown();
            allowRead.await();
            return Collections.emptyMap();
        }).when(localStore).setFlag(ids, Flag.SEEN, true);
        doAnswer(call -> {
            unreadStarted.countDown();
            allowUnread.await();
            return Collections.emptyMap();
        }).when(localStore).setFlag(ids, Flag.SEEN, false);

        try {
            controller.markMessageAsOpened(accountId, localNewMessage1);
            assertTrue(readStarted.await(3, TimeUnit.SECONDS));
            controller.setMessageRead(accountId, localNewMessage1, false);
            verify(localNewMessage1).setFlagInternal(Flag.SEEN, false);
            assertEquals(Boolean.FALSE, cache.getFlagForMessage(id, Flag.SEEN));

            allowRead.countDown();
            assertTrue(unreadStarted.await(3, TimeUnit.SECONDS));
            assertEquals(Boolean.FALSE, cache.getFlagForMessage(id, Flag.SEEN));
            controller.putBackground("drain", null, drained::countDown);
        } finally {
            allowRead.countDown();
            allowUnread.countDown();
        }
        assertTrue(drained.await(3, TimeUnit.SECONDS));
        assertNull(cache.getFlagForMessage(id, Flag.SEEN));
    }

    @Test
    public void reopeningBeforeManualUnreadCommits_marksReadEvenWhenLoadedModelStillSaysRead() throws Exception {
        long id = 41L;
        List<Long> ids = Collections.singletonList(id);
        when(localNewMessage1.getDatabaseId()).thenReturn(id);
        when(localNewMessage2.getDatabaseId()).thenReturn(id);
        when(localNewMessage2.isSet(Flag.SEEN)).thenReturn(true);
        when(localNewMessage2.makeMessageReference()).thenReturn(new MessageReference(accountId, FOLDER_ID, "41"));
        CountDownLatch allowUnread = new CountDownLatch(1);
        doAnswer(call -> {
            allowUnread.await();
            return Collections.emptyMap();
        }).when(localStore).setFlag(ids, Flag.SEEN, false);

        try {
            controller.setMessageRead(accountId, localNewMessage1, false);
            controller.markMessageAsOpened(accountId, localNewMessage2);
            assertEquals(Boolean.TRUE, MessageListCache.getCache(accountId).getFlagForMessage(id, Flag.SEEN));
        } finally {
            allowUnread.countDown();
        }
        verify(localStore, timeout(3000)).setFlag(ids, Flag.SEEN, true);
    }

    @Test
    public void openingFromStaleReadMetadata_checksCommittedStateAndSkipsAlreadyReadWrites() throws Exception {
        long id = 41L;
        List<Long> ids = Collections.singletonList(id);
        when(localNewMessage1.getDatabaseId()).thenReturn(id);
        when(localNewMessage1.isSet(Flag.SEEN)).thenReturn(true);
        when(localNewMessage1.makeMessageReference()).thenReturn(new MessageReference(accountId, FOLDER_ID, "41"));
        when(localStore.isMessageUnread(id)).thenReturn(true, false);

        controller.markMessageAsOpened(accountId, localNewMessage1);
        controller.markMessageAsOpened(accountId, localNewMessage1);
        CountDownLatch drained = new CountDownLatch(1);
        controller.putBackground("drain", null, drained::countDown);

        assertTrue(drained.await(3, TimeUnit.SECONDS));
        verify(localStore).setFlag(ids, Flag.SEEN, true);
        verify(localStore, org.mockito.Mockito.times(2)).isMessageUnread(id);
    }

    @Test
    public void moveWithUnsupportedBackend_restoresSelectedRowAfterQueueDrains() throws Exception {
        MessageReference reference = new MessageReference(accountId, FOLDER_ID, "41");
        List<MessageReference> selected = Collections.singletonList(reference);
        when(localFolder.getMessagesByReference(selected)).thenReturn(Collections.singletonList(localNewMessage1));
        when(localNewMessage1.getDatabaseId()).thenReturn(41L);
        when(localNewMessage1.getFolder()).thenReturn(localFolder);
        when(backend.getSupportsMove()).thenReturn(false);

        MessageListCache cache = MessageListCache.getCache(accountId);
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch drained = new CountDownLatch(1);
        controller.putBackground("pause before move", null, () -> {
            try {
                unblock.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            controller.moveMessages(accountId, FOLDER_ID, selected, SENT_FOLDER_ID);
            assertTrue(cache.isMessageHidden(41L, FOLDER_ID));
        } finally {
            unblock.countDown();
        }
        controller.putBackground("drain", null, drained::countDown);
        assertTrue(drained.await(10, TimeUnit.SECONDS));
        assertFalse(cache.isMessageHidden(41L, FOLDER_ID));
    }

    @Test
    public void moveOfMixedSelection_releasesLocalOnlyRowAfterMovingServerRow() throws Exception {
        List<MessageReference> selected = Arrays.asList(
            new MessageReference(accountId, FOLDER_ID, "41"), new MessageReference(accountId, FOLDER_ID, "FAKE42")
        );
        when(localFolder.getMessagesByReference(selected)).thenReturn(Arrays.asList(localNewMessage1, localNewMessage2));
        when(localNewMessage1.getUid()).thenReturn("41");
        when(localNewMessage1.getDatabaseId()).thenReturn(41L);
        when(localNewMessage1.getFolder()).thenReturn(localFolder);
        when(localNewMessage2.getUid()).thenReturn("FAKE42");
        when(localNewMessage2.getDatabaseId()).thenReturn(42L);
        when(localNewMessage2.getFolder()).thenReturn(localFolder);
        when(backend.getSupportsMove()).thenReturn(true);
        when(localStore.getFolder(SENT_FOLDER_ID)).thenReturn(sentFolder);
        when(localFolder.getMessagesByUids(Collections.singletonList("41"))).thenReturn(Collections.singletonList(localNewMessage1));
        ListenableMessageStore store = mock(ListenableMessageStore.class);
        when(messageStoreManager.getMessageStore(accountId)).thenReturn(store);
        when(store.moveMessages(Collections.singletonList(41L), SENT_FOLDER_ID)).thenReturn(Collections.singletonMap(41L, 51L));
        when(store.getMessageServerIds(ArgumentMatchers.<Collection<Long>>any())).thenReturn(Collections.singletonMap(51L, "FAKE51"));

        controller.moveMessages(accountId, FOLDER_ID, selected, SENT_FOLDER_ID);
        CountDownLatch drained = new CountDownLatch(1);
        controller.putBackground("drain", null, drained::countDown);
        assertTrue(drained.await(10, TimeUnit.SECONDS));
        verify(store).moveMessages(Collections.singletonList(41L), SENT_FOLDER_ID);
        MessageListCache cache = MessageListCache.getCache(accountId);
        assertFalse(cache.isMessageHidden(41L, FOLDER_ID));
        assertFalse(cache.isMessageHidden(42L, FOLDER_ID));
    }

    @Test
    public void moveDestinationOpenFailure_restoresSelectedRow() throws Exception {
        List<MessageReference> selected = Collections.singletonList(new MessageReference(accountId, FOLDER_ID, "41"));
        when(localFolder.getMessagesByReference(selected)).thenReturn(Collections.singletonList(localNewMessage1));
        when(localNewMessage1.getDatabaseId()).thenReturn(41L);
        when(localNewMessage1.getFolder()).thenReturn(localFolder);
        when(backend.getSupportsMove()).thenReturn(true);
        when(localStore.getFolder(SENT_FOLDER_ID)).thenReturn(sentFolder);
        doThrow(new MessagingException("destination unavailable")).when(sentFolder).open();

        controller.moveMessages(accountId, FOLDER_ID, selected, SENT_FOLDER_ID);
        CountDownLatch drained = new CountDownLatch(1);
        controller.putBackground("drain", null, drained::countDown);
        assertTrue(drained.await(10, TimeUnit.SECONDS));
        verify(sentFolder).open();
        assertFalse(MessageListCache.getCache(accountId).isMessageHidden(41L, FOLDER_ID));
    }

    @Test
    public void sendMessage_whenOutboxWriteFails_doesNotScheduleDelivery() {
        MessagingController sender = spy(controller);
        doThrow(new IllegalStateException("Outbox write failed"))
            .when(sender).queueMessageForSending(accountId, localMessageToSend1, null);

        assertFalse(sender.sendMessage(accountId, localMessageToSend1, null, listener));
        verify(sender, never()).sendPendingMessages(accountId, listener);
    }

    @Test
    public void sendMessage_whenSchedulingFailsAfterCommit_returnsQueueAcknowledgement() {
        MessagingController sender = spy(controller);
        org.mockito.Mockito.doReturn(42L).when(sender).queueMessageForSending(accountId, localMessageToSend1, null);
        doThrow(new IllegalStateException("Scheduling failed")).when(sender).sendPendingMessages(accountId, listener);

        assertTrue(sender.sendMessage(accountId, localMessageToSend1, null, listener));
        InOrder writes = inOrder(sender);
        writes.verify(sender).queueMessageForSending(accountId, localMessageToSend1, null);
        writes.verify(sender).sendPendingMessages(accountId, listener);
        verify(sender).queueMessageForSending(accountId, localMessageToSend1, null);
    }

    @Test
    public void clearFolderSynchronous_shouldOpenFolderForWriting() throws MessagingException {
        controller.clearFolderSynchronous(accountId, FOLDER_ID);

        verify(localFolder).open();
    }

    @Test
    public void clearFolderSynchronous_shouldClearAllMessagesInTheFolder() throws MessagingException {
        controller.clearFolderSynchronous(accountId, FOLDER_ID);

        verify(localFolder).clearAllMessages();
    }

    @Test
    public void refreshRemoteSynchronous_shouldCallBackend() throws MessagingException {
        controller.refreshFolderListSynchronous(accountId);

        verify(backend).refreshFolderList();
    }

    private void setupRemoteSearch() throws Exception {
        remoteMessages = new ArrayList<>();
        Collections.addAll(remoteMessages, "oldMessageUid", "newMessageUid1", "newMessageUid2");
        List<String> newRemoteMessages = new ArrayList<>();
        Collections.addAll(newRemoteMessages, "newMessageUid1", "newMessageUid2");

        when(backend.search(eq(FOLDER_NAME), anyString(), nullable(Set.class), nullable(Set.class), eq(false)))
            .thenReturn(new MailboxSearchResult(remoteMessages, 41L));
        when(localFolder.extractNewMessages(remoteMessages)).thenReturn(newRemoteMessages);
        // First message was synced while displaying the search count.
        when(localFolder.extractNewMessages(newRemoteMessages)).thenReturn(Collections.singletonList("newMessageUid2"));
        reqFlags = Collections.singleton(Flag.ANSWERED);
        forbiddenFlags = Collections.singleton(Flag.DELETED);

        account = FakeLegacyAccount.create(accountId, null, 50);
        when(accountManager.findById(accountId)).thenReturn(account);
    }

    @Test
    public void searchRemoteMessagesSynchronous_missingAccountFinishesWithoutAccessingMail() throws Exception {
        when(accountManager.findById(accountId)).thenReturn(null);

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "synthetic query",
                reqFlags, forbiddenFlags, listener);

        InOrder events = inOrder(listener);
        events.verify(listener).remoteSearchStarted(FOLDER_ID);
        events.verify(listener).remoteSearchFailed(null, "Account not found");
        events.verify(listener).remoteSearchFinished(FOLDER_ID, 0, 0, Collections.<String>emptyList());
        verify(localStoreProvider, never()).getInstance(accountId);
        verifyNoMoreInteractions(listener);
    }

    @Test
    public void searchRemoteMessages_doesNotLogQueryOrServerEcho() throws Exception {
        setupRemoteSearch();
        String privateQuery = "synthetic-private-search-9821";
        when(backend.search(anyString(), anyString(), nullable(Set.class), nullable(Set.class), eq(false)))
                .thenThrow(new MessagingException("Server echoed " + privateQuery));

        controller.searchRemoteMessages(accountId, FOLDER_ID, privateQuery, reqFlags, forbiddenFlags, listener)
                .get(5, TimeUnit.SECONDS);

        verify(listener).remoteSearchFailed(null, "Server echoed " + privateQuery);
        verify(listener).remoteSearchFinished(FOLDER_ID, 0, 50, Collections.<String>emptyList());
        for (org.mockito.invocation.Invocation invocation : org.mockito.Mockito.mockingDetails(syncLogger).getInvocations()) {
            for (Object argument : invocation.getArguments()) {
                Object logged = argument instanceof kotlin.jvm.functions.Function0
                        ? ((kotlin.jvm.functions.Function0<?>) argument).invoke() : argument;
                assertFalse("Remote search query leaked through the logger",
                        String.valueOf(logged).contains(privateQuery));
            }
        }
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldNotifyStartedListingRemoteMessages() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(listener).remoteSearchStarted(FOLDER_ID);
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldQueryRemoteFolder() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(backend).search(FOLDER_NAME, "query", reqFlags, forbiddenFlags, false);
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldAskLocalFolderToDetermineNewMessages() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(localFolder).extractNewMessages(remoteMessages);
    }

    @Test
    public void searchRemoteMessagesSynchronous_rechecksOnlyThePageWithoutLoadingEnvelopes() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(localFolder).extractNewMessages(Arrays.asList("newMessageUid1", "newMessageUid2"));
        verify(localFolder, never()).getMessage(anyString());
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldNotTryAndGetOldMessages() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(localFolder, never()).getMessage("oldMessageUid");
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldFetchNewMessages() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        ArgumentCaptor<SearchPage> page = ArgumentCaptor.forClass(SearchPage.class);
        verify(backend).downloadSearchPage(page.capture());
        org.junit.Assert.assertEquals(Collections.singletonList("newMessageUid2"), page.getValue());
        org.junit.Assert.assertEquals(41L, page.getValue().getEpoch());
        org.junit.Assert.assertEquals(FOLDER_NAME, page.getValue().getServerId());
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldNotFetchExistingMessages() throws Exception {
        setupRemoteSearch();

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(backend, never()).downloadSearchPage(ArgumentMatchers.argThat(
            page -> page != null && page.contains("newMessageUid1")
        ));
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldNotifyOnFailure() throws Exception {
        setupRemoteSearch();
        when(backend.search(anyString(), anyString(), nullable(Set.class), nullable(Set.class), eq(false)))
            .thenThrow(new MessagingException("Test"));

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(listener).remoteSearchFailed(null, "Test");
    }

    @Test
    public void searchRemoteMessagesSynchronous_shouldNotifyOnFinish() throws Exception {
        setupRemoteSearch();
        when(backend.search(anyString(), nullable(String.class), nullable(Set.class), nullable(Set.class), eq(false)))
            .thenThrow(new MessagingException("Test"));

        controller.searchRemoteMessagesSynchronous(accountId, FOLDER_ID, "query", reqFlags, forbiddenFlags, listener);

        verify(listener).remoteSearchFinished(FOLDER_ID, 0, 50, Collections.<String>emptyList());
    }

    @Test
    public void sendPendingMessagesSynchronous_withNonExistentOutbox_shouldNotStartSync() throws MessagingException {
        when(localFolder.exists()).thenReturn(false);
        controller.addListener(listener);

        controller.sendPendingMessagesSynchronous(accountId);

        verifyNoMoreInteractions(listener);
    }

    @Test
    public void sendPendingMessagesSynchronous_shouldSetProgress() throws MessagingException {
        setupAccountWithMessageToSend();

        controller.sendPendingMessagesSynchronous(accountId);

        verify(listener).synchronizeMailboxProgress(accountId, FOLDER_ID, 0, 1);
    }

    @Test
    public void sendPendingMessagesSynchronous_shouldSendMessageUsingTransport() throws MessagingException {
        setupAccountWithMessageToSend();

        controller.sendPendingMessagesSynchronous(accountId);

        verify(backend).sendMessage(localMessageToSend1);
    }

    @Test
    public void sendPendingMessagesSynchronous_recordsOwnershipBeforeTransportAndAcceptanceAfter() throws MessagingException {
        setupAccountWithMessageToSend();

        controller.sendPendingMessagesSynchronous(accountId);

        OutboxStateRepository repository = localStore.getOutboxStateRepository();
        InOrder ordering = inOrder(repository, backend);
        ordering.verify(repository).claimSubmission(42L, FOLDER_ID, "localMessageToSend1");
        ordering.verify(backend).sendMessage(localMessageToSend1);
        ordering.verify(repository).markAccepted(42L, "synthetic-attempt");
    }

    @Test
    public void sendPendingMessagesSynchronous_preservesNotificationWhenOutboxEnumerationFails() throws MessagingException {
        setupAccountWithMessageToSend();
        when(localStore.getOutboxStateRepository().getOutboxRows(FOLDER_ID))
            .thenThrow(new IllegalStateException("Synthetic cursor failure"));

        controller.sendPendingMessagesSynchronous(accountId);

        verify(backend, never()).sendMessage(any());
        verify(notificationController, never()).clearSendFailedNotification(accountId);
    }

    @Test
    public void skippedReplacementKeepsItsFailedSendNotification() throws MessagingException {
        setupAccountWithMessageToSend();
        when(localMessageToSend1.getUid()).thenReturn("replacement-uid");

        controller.sendPendingMessagesSynchronous(accountId);

        verify(backend, never()).sendMessage(any());
        verify(notificationController, never()).clearSendFailedNotification(accountId);
    }

    @Test
    public void sendPendingMessagesSynchronous_whenMessageSentSuccesfully_shouldUpdateProgress() throws MessagingException {
        setupAccountWithMessageToSend();

        controller.sendPendingMessagesSynchronous(accountId);

        verify(listener).synchronizeMailboxProgress(accountId, FOLDER_ID, 1, 1);
    }

    @Test
    public void sendPendingMessagesSynchronous_shouldUpdateProgress() throws MessagingException {
        setupAccountWithMessageToSend();

        controller.sendPendingMessagesSynchronous(accountId);

        verify(listener).synchronizeMailboxProgress(accountId, FOLDER_ID, 1, 1);
    }

    @Test
    public void sendPendingMessagesSynchronous_withAuthenticationFailure_shouldNotify() throws MessagingException {
        setupAccountWithMessageToSend();
        doThrow(new AuthenticationFailedException("Test")).when(backend).sendMessage(localMessageToSend1);

        controller.sendPendingMessagesSynchronous(accountId);

        verify(notificationController).showAuthenticationErrorNotification(accountId, false);
    }

    @Test
    public void sendPendingMessagesSynchronous_withRevokedCredentials_shouldShowInAppErrorAndFinishFailure()
            throws MessagingException {
        inAppAuthenticationNotifications = true;
        setupAccountWithMessageToSend();
        doThrow(new AuthenticationFailedException("Login required")).when(backend).sendMessage(localMessageToSend1);

        controller.sendPendingMessagesSynchronous(accountId);

        ArgumentCaptor<Notification> notification = ArgumentCaptor.forClass(Notification.class);
        verify(notificationManager).send(notification.capture());
        assertTrue(notification.getValue() instanceof AuthenticationErrorNotification);
        assertFalse(((AuthenticationErrorNotification) notification.getValue()).isIncomingServerError());
        verify(notificationController).showAuthenticationErrorNotification(accountId, false);
        verify(listener).synchronizeMailboxFailed(eq(accountId), eq(FOLDER_ID), anyString());
        verify(localMessageToSend1).setFlag(Flag.X_SEND_FAILED, true);
    }

    @Test
    public void handleException_withRevokedIncomingCredentials_shouldShowInAppAndSystemRecovery() {
        inAppAuthenticationNotifications = true;

        controller.handleException(accountId, new AuthenticationFailedException("Login required"));

        ArgumentCaptor<Notification> notification = ArgumentCaptor.forClass(Notification.class);
        verify(notificationManager).send(notification.capture());
        assertTrue(notification.getValue() instanceof AuthenticationErrorNotification);
        assertTrue(((AuthenticationErrorNotification) notification.getValue()).isIncomingServerError());
        verify(notificationController).showAuthenticationErrorNotification(accountId, true);
    }

    @Test
    public void checkAuthenticationProblem_afterAccountRemoval_shouldNotCrashOrPost() {
        inAppAuthenticationNotifications = true;
        when(accountManager.findById(accountId)).thenReturn(null);

        controller.checkAuthenticationProblem(accountId);

        verify(notificationManager, never()).send(ArgumentMatchers.any(Notification.class));
        verify(notificationManager, never()).dismiss(ArgumentMatchers.any(Notification.class));
    }

    @Test
    public void checkAuthenticationProblem_whenAccountDisappearsDuringCleanup_shouldNotCrash() {
        inAppAuthenticationNotifications = true;
        LegacyAccount authenticatedAccount = mock(LegacyAccount.class);
        ServerSettings settings = new ServerSettings(
                "imap", "imap.example.invalid", 993, ConnectionSecurity.SSL_TLS_REQUIRED,
                AuthType.XOAUTH2, "synthetic-user", null, null);
        when(authenticatedAccount.getIncomingServerSettings()).thenReturn(settings);
        when(authenticatedAccount.getOAuthState()).thenReturn("captured-authorization");
        when(accountManager.findById(accountId)).thenReturn(authenticatedAccount, authenticatedAccount, null);

        controller.checkAuthenticationProblem(accountId);

        verify(notificationManager, never()).send(ArgumentMatchers.any(Notification.class));
        verify(notificationManager, never()).dismiss(ArgumentMatchers.any(Notification.class));
    }

    @Test
    public void sendPendingMessagesSynchronous_withCertificateFailure_shouldNotify() throws MessagingException {
        setupAccountWithMessageToSend();
        doThrow(new CertificateValidationException(emptyList(), new CertificateChainException("", null, null)))
            .when(backend).sendMessage(localMessageToSend1);

        controller.sendPendingMessagesSynchronous(accountId);

        verify(notificationController).showCertificateErrorNotification(accountId, false);
    }

    private void setupAccountWithMessageToSend() throws MessagingException {
        account = FakeLegacyAccount.create(accountId, SENT_FOLDER_ID, 0);
        when(accountManager.findById(accountId)).thenReturn(account);
        when(localStore.getFolder(SENT_FOLDER_ID)).thenReturn(sentFolder);
        when(sentFolder.getDatabaseId()).thenReturn(SENT_FOLDER_ID);
        when(localFolder.exists()).thenReturn(true);
        when(localFolder.getMessage(42L)).thenReturn(localMessageToSend1);
        when(localMessageToSend1.getUid()).thenReturn("localMessageToSend1");
        when(localMessageToSend1.getDatabaseId()).thenReturn(42L);
        when(localMessageToSend1.getHeader(LegacyMail.IDENTITY_HEADER)).thenReturn(new String[]{});

        OutboxState outboxState = new OutboxState(SendState.READY, 0, null, 0);
        OutboxStateRepository outboxStateRepository = mock(OutboxStateRepository.class);
        when(outboxStateRepository.getOutboxRows(FOLDER_ID)).thenReturn(Collections.singletonList(new kotlin.Pair<>(42L, "localMessageToSend1")));
        when(outboxStateRepository.getOutboxState(42L)).thenReturn(outboxState);
        when(outboxStateRepository.claimSubmission(42L, FOLDER_ID, "localMessageToSend1")).thenReturn(
            new OutboxSubmission("synthetic-attempt", OutboxSubmission.Disposition.SUBMITTING, false));

        when(localStore.getOutboxStateRepository()).thenReturn(outboxStateRepository);
        controller.addListener(listener);
    }

    private void configureManualRefresh() {
        account = spy(account);
        org.mockito.Mockito.doReturn(true).when(account).isFinishedSetup();
        org.mockito.Mockito.doReturn(Expunge.EXPUNGE_ON_POLL).when(account).getExpungePolicy();
        org.mockito.Mockito.doReturn(System.currentTimeMillis()).when(account).getLastFolderListRefreshTime();
        when(accountManager.findById(accountId)).thenReturn(account);
        when(localFolder.isVisible()).thenReturn(true);
        when(localFolder.isSyncEnabled()).thenReturn(true);
    }

    private LocalFolder refreshFolder(long id, String serverId, boolean visible, boolean enabled, boolean localOnly)
            throws MessagingException {
        LocalFolder folder = mock(LocalFolder.class);
        when(folder.getDatabaseId()).thenReturn(id);
        when(folder.getServerId()).thenReturn(serverId);
        when(folder.isVisible()).thenReturn(visible);
        when(folder.isSyncEnabled()).thenReturn(enabled);
        when(folder.isLocalOnly()).thenReturn(localOnly);
        when(localStore.getFolder(id)).thenReturn(folder);
        return folder;
    }

    @Test
    public void accountInboundUsesOnlyConfiguredRemoteFoldersWithoutSendsPendingChangesOrExpunge() throws Exception {
        configureManualRefresh();
        LocalFolder hidden = refreshFolder(41, "hidden", false, true, false);
        LocalFolder manual = refreshFolder(42, "manual", true, false, false);
        LocalFolder local = refreshFolder(43, "outbox", true, true, true);
        when(localStore.getPersonalNamespaces(false)).thenReturn(Arrays.asList(hidden, manual, local, localFolder));
        controller.synchronizeAccountInbound(account);
        CountDownLatch done = new CountDownLatch(1);
        controller.putBackground("drain account sync", null, done::countDown);
        assertTrue(done.await(5, TimeUnit.SECONDS));
        ArgumentCaptor<SyncConfig> config = ArgumentCaptor.forClass(SyncConfig.class);
        verify(backend).sync(eq(FOLDER_NAME), config.capture(), any());
        assertEquals(SyncConfig.ExpungePolicy.MANUALLY, config.getValue().getExpungePolicy());
        verifyNoMoreInteractions(backend);
        verify(localStore, never()).getPendingCommands();
        verify(localStore, never()).getOutboxStateRepository();
    }

    @Test
    public void accountManualRefreshIncludesActiveRemoteOnceAndReportsFailureAfterOtherFolders() throws Exception {
        configureManualRefresh();
        LocalFolder manual = refreshFolder(42, "manual", true, false, false);
        LocalFolder local = refreshFolder(43, "outbox", true, true, true);
        when(localStore.getPersonalNamespaces(false)).thenReturn(Arrays.asList(localFolder, manual, local));
        doThrow(new IllegalStateException("synthetic")).when(backend).sync(eq(FOLDER_NAME), any(), any());
        assertFalse(runManualRefresh(42L));
        ArgumentCaptor<SyncConfig> config = ArgumentCaptor.forClass(SyncConfig.class);
        verify(backend).sync(eq("manual"), config.capture(), any());
        assertEquals(SyncConfig.ExpungePolicy.ON_POLL, config.getValue().getExpungePolicy());
        assertFalse(runManualRefresh(FOLDER_ID));
        verify(backend, org.mockito.Mockito.times(2)).sync(eq(FOLDER_NAME), any(), any());
        assertFalse(runManualRefresh(43L));
        verify(backend, never()).sync(eq("outbox"), any(), any());
        verify(backend, org.mockito.Mockito.times(1)).sync(eq("manual"), any(), any());
        when(localStore.getPersonalNamespaces(false)).thenReturn(Collections.singletonList(local));
        assertTrue(runManualRefresh(43L));
    }

    private boolean runManualRefresh(Long folderId) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean result = new java.util.concurrent.atomic.AtomicBoolean();
        controller.synchronizeAccountForManualRefresh(accountId, folderId, null, success -> {
            result.set(success);
            done.countDown();
            return kotlin.Unit.INSTANCE;
        });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        return result.get();
    }

    private void configureBackendManager() {
        when(backendManager.getBackend(account.getId())).thenReturn(backend);
    }

    private void configureAccount() {
        accountId = AccountIdFactory.INSTANCE.create();
        account = FakeLegacyAccount.create(accountId, null, 0);
        when(accountManager.findById(accountId)).thenReturn(account);
        when(accountManager.findAll()).thenReturn(Collections.singletonList(account));
    }

    private void configureLocalStore() throws MessagingException {
        when(localStore.getFolder(FOLDER_NAME)).thenReturn(localFolder);
        when(localStore.getFolder(FOLDER_ID)).thenReturn(localFolder);
        when(localFolder.exists()).thenReturn(true);
        when(localFolder.getDatabaseId()).thenReturn(FOLDER_ID);
        when(localFolder.getServerId()).thenReturn(FOLDER_NAME);
        when(localStore.getPersonalNamespaces(false)).thenReturn(Collections.singletonList(localFolder));
        when(localStoreProvider.getInstance(accountId)).thenReturn(localStore);
    }
}
