package app.smallthings.email.legacy.notification

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.MockHelper.mockBuilder
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.thunderbird.components.core.logging.Logger
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.Answers
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric

class NotificationActionServiceTest : RobolectricTest() {
    private val accountManager = mock<LegacyAccountManager>()
    private val messagingController = mock<MessagingController>()
    private val localStoreProvider = mock<LocalStoreProvider>()
    private val interactionPreferences = mock<InteractionSettingsPreferenceManager>()
    private val messages = LinkedBlockingQueue<String>()
    private val logger = mock<Logger>(defaultAnswer = { invocation ->
        invocation.arguments.filterIsInstance<Function0<*>>().forEach { messages.add(it.invoke().toString()) }
        Answers.RETURNS_DEFAULTS.answer(invocation)
    })

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { accountManager }
                    single { messagingController }
                    single { interactionPreferences }
                    single { localStoreProvider }
                    single<Logger> { this@NotificationActionServiceTest.logger }
                    single<CoroutineScope>(named("AppCoroutineScope")) { CoroutineScope(UnconfinedTestDispatcher()) }
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `onStartCommand should ignore an invalid account id without accessing accounts`() {
        // Arrange
        val testSubject = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val intent = Intent().putExtra(EXTRA_ACCOUNT_UUID, "not-a-uuid")

        // Act
        val result = testSubject.onStartCommand(intent, 0, 1)

        // Assert
        assertThat(result).isEqualTo(android.app.Service.START_NOT_STICKY)
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("NotificationActionService started with startId = 1")
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Missing or invalid account ID")
        verifyNoInteractions(accountManager, messagingController)
    }

    @Test
    fun `malformed references are reported without logging their content`() {
        val service = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val intent = Intent(ACTION_SPAM)
            .putExtra(EXTRA_ACCOUNT_UUID, "11111111-1111-4111-8111-111111111111")
            .putExtra(EXTRA_MESSAGE_REFERENCE, "synthetic-private-malformed-reference")

        service.onStartCommand(intent, 0, 2)

        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("NotificationActionService started with startId = 2")
        // The next informational record announces the action.
        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Invalid notification message reference")
        verifyNoInteractions(accountManager, messagingController, localStoreProvider)
    }

    @Test
    fun `stale spam action retains the notification and can be retried when its folder returns`() {
        val service = Robolectric.buildService(NotificationActionService::class.java).create().get()
        val accountId = AccountIdFactory.of("11111111-1111-4111-8111-111111111111")
        val message = MessageReference(accountId, folderId = 1, uid = "synthetic-message")
        val spamFolderId = 2L
        val account = mock<LegacyAccount>()
        val store = mock<LocalStore>()
        val spamFolder = mock<LocalFolder>()
        whenever(accountManager.findById(accountId)).thenReturn(account)
        whenever(account.spamFolderId).thenReturn(spamFolderId)
        whenever(interactionPreferences.getConfig()).thenReturn(InteractionSettings(isConfirmSpam = false))
        whenever(messagingController.isMoveCapable(accountId)).thenReturn(true)
        whenever(localStoreProvider.getInstance(accountId)).thenReturn(store)
        whenever(store.getFolder(spamFolderId)).thenReturn(spamFolder)
        whenever(spamFolder.exists()).thenReturn(false, true)
        val intent = NotificationActionIntents.createMarkMessageAsSpamIntent(service, message)

        service.onStartCommand(intent, 0, 3)

        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        checkNotNull(messages.poll(5, TimeUnit.SECONDS))
        assertThat(messages.poll(5, TimeUnit.SECONDS)).isEqualTo("Spam folder unavailable for notification action")
        verify(messagingController, never()).moveMessage(accountId, message.folderId, message, spamFolderId)
        verify(messagingController, never()).cancelNotificationForMessage(accountId, message)
        verify(messagingController, never()).cancelNotificationsForAccount(accountId)

        service.onStartCommand(intent, 0, 4)

        verify(messagingController, timeout(5_000)).cancelNotificationForMessage(accountId, message)
        verify(messagingController).moveMessage(accountId, message.folderId, message, spamFolderId)
    }
}

class SingleMessageNotificationCreatorTest : RobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private val notificationPreferenceManager = FakeNotificationPreferenceManager()
    private val resourceProvider = TestAvatarNotificationResourceProvider()
    private val lockScreenNotificationCreator = mock<LockScreenNotificationCreator>()
    private val notification = mock<Notification>()
    private val builder = mockBuilder<NotificationCompat.Builder> {
        on { build() } doReturn notification
    }

    private lateinit var testSubject: SingleMessageNotificationCreator

    @Before
    fun setUp() {
        testSubject = SingleMessageNotificationCreator(
            notificationHelper = createNotificationHelper(),
            actionCreator = createNotificationActionCreator(),
            resourceProvider = resourceProvider,
            lockScreenNotificationCreator = lockScreenNotificationCreator,
            notificationPreferenceManager = notificationPreferenceManager,
            application = ApplicationProvider.getApplicationContext<Application>(),
        )
    }

    @Test
    fun `create notification looks up avatar when notification contact pictures are enabled`() {
        notificationPreferenceManager.setShowContactPictureInNotification(true)

        testSubject.createSingleNotification(
            baseNotificationData = createBaseNotificationData(),
            singleNotificationData = createSingleNotificationData(),
        )

        assertThat(resourceProvider.avatarCalls).isEqualTo(1)
    }

    @Test
    fun `legacy disabled contact-picture preference does not disable notification avatars`() {
        notificationPreferenceManager.setShowContactPictureInNotification(false)

        testSubject.createSingleNotification(
            baseNotificationData = createBaseNotificationData(),
            singleNotificationData = createSingleNotificationData(),
        )

        assertThat(resourceProvider.avatarCalls).isEqualTo(1)
    }

    @Test
    fun `create notification posts notification synchronously`() {
        val notificationHelper = createNotificationHelper()
        testSubject = SingleMessageNotificationCreator(
            notificationHelper = notificationHelper,
            actionCreator = createNotificationActionCreator(),
            resourceProvider = resourceProvider,
            lockScreenNotificationCreator = lockScreenNotificationCreator,
            notificationPreferenceManager = notificationPreferenceManager,
            application = ApplicationProvider.getApplicationContext<Application>(),
        )

        testSubject.createSingleNotification(
            baseNotificationData = createBaseNotificationData(),
            singleNotificationData = createSingleNotificationData(),
        )

        verify(notificationHelper).notify(eq(accountId), eq(23), eq(notification))
    }

    @Test
    fun `group child receives explicit privacy even when legacy add-lockscreen flag is false`() {
        val base = createBaseNotificationData().copy(newMessagesCount = 23)
        testSubject.createSingleNotification(
            baseNotificationData = base,
            singleNotificationData = createSingleNotificationData(),
        )
        verify(lockScreenNotificationCreator).configureLockScreenNotification(builder, base.copy(newMessagesCount = 1))
    }

    @Test
    fun `phone and Wear actions bind fresh intents for the exact single message`() {
        val plan = NotificationActionPlan.single(
            order = listOf("spam", "star", "archive"),
            cutoff = 3,
            hasArchive = true,
            hasSpam = true,
            phoneDelete = true,
            confirmDelete = false,
            confirmSpam = false,
        )
        val data = createSingleNotificationData().copy(actionPlan = plan)
        val message = data.content.messageReference
        val phoneSpam = mock<PendingIntent>()
        val phoneStar = mock<PendingIntent>()
        val phoneArchive = mock<PendingIntent>()
        val wear = List(5) { mock<PendingIntent>() }
        val creator = mock<NotificationActionCreator> {
            on { createMarkMessageAsSpamPendingIntent(message) }.thenReturn(phoneSpam, wear[4])
            on { createMarkMessageAsStarPendingIntent(message) } doReturn phoneStar
            on { createArchiveMessagePendingIntent(message) }.thenReturn(phoneArchive, wear[3])
            on { createReplyPendingIntent(message) } doReturn wear[0]
            on { createMarkMessageAsReadPendingIntent(message) } doReturn wear[1]
            on { createDeleteMessagePendingIntent(message) } doReturn wear[2]
        }

        builder.addMailActions(data, resourceProvider, creator)

        val extender = argumentCaptor<NotificationCompat.Extender>()
        inOrder(creator, builder) {
            verify(creator).createMarkMessageAsSpamPendingIntent(message)
            verify(builder).addAction(15, "Spam", phoneSpam)
            verify(creator).createMarkMessageAsStarPendingIntent(message)
            verify(builder).addAction(16, "Star", phoneStar)
            verify(creator).createArchiveMessagePendingIntent(message)
            verify(builder).addAction(14, "Archive", phoneArchive)
            verify(creator).createReplyPendingIntent(message)
            verify(creator).createMarkMessageAsReadPendingIntent(message)
            verify(creator).createDeleteMessagePendingIntent(message)
            verify(creator).createArchiveMessagePendingIntent(message)
            verify(creator).createMarkMessageAsSpamPendingIntent(message)
            verify(builder).extend(extender.capture())
        }
        val actions = (extender.firstValue as NotificationCompat.WearableExtender).actions
        assertThat(actions.map { it.iconCompat?.resId }).isEqualTo(listOf(11, 8, 9, 10, 12))
        assertThat(actions.map { it.title.toString() }).isEqualTo(listOf("Reply", "Mark Read", "Delete", "Archive", "Spam"))
        assertThat(actions.map { it.actionIntent }).isEqualTo(wear)
    }

    @Test
    fun `summary does not route single actions or use plural labels on the phone`() {
        val messages = List(6) { MessageReference(accountId, 1, "uid$it") }
        val data = SummaryInboxNotificationData(
            notificationId = 23,
            isSilent = false,
            timestamp = 9000,
            content = List(5) { "Summary" },
            additionalMessagesCount = 1,
            messageReferences = messages,
            actionPlan = NotificationActionPlan.summary(hasArchive = true, confirmDelete = false),
        )
        val read = mock<PendingIntent>()
        val delete = mock<PendingIntent>()
        val wear = List(3) { mock<PendingIntent>() }
        val creator = mock<NotificationActionCreator> {
            on { createMarkAllAsReadPendingIntent(accountId, messages) }.thenReturn(read, wear[0])
            on { createDeleteAllPendingIntent(accountId, messages) }.thenReturn(delete, wear[1])
            on { createArchiveAllPendingIntent(accountId, messages) } doReturn wear[2]
        }

        builder.addMailActions(accountId, data, resourceProvider, creator)

        val extender = argumentCaptor<NotificationCompat.Extender>()
        inOrder(creator, builder) {
            verify(creator).createMarkAllAsReadPendingIntent(accountId, messages)
            verify(builder).addAction(2, "Mark Read", read)
            verify(creator).createDeleteAllPendingIntent(accountId, messages)
            verify(builder).addAction(3, "Delete", delete)
            verify(creator).createMarkAllAsReadPendingIntent(accountId, messages)
            verify(creator).createDeleteAllPendingIntent(accountId, messages)
            verify(creator).createArchiveAllPendingIntent(accountId, messages)
            verify(builder).extend(extender.capture())
        }
        val actions = (extender.firstValue as NotificationCompat.WearableExtender).actions
        assertThat(actions.map { it.iconCompat?.resId }).isEqualTo(listOf(8, 9, 10))
        assertThat(actions.map { it.title.toString() }).isEqualTo(listOf("Mark All Read", "Delete All", "Archive All"))
        assertThat(actions.map { it.actionIntent }).isEqualTo(wear)
    }

    @Test(expected = IllegalStateException::class)
    fun `group rejects a phone archive before any publication`() {
        NotificationActionPlan(listOf(NotificationAction.MarkAsRead, NotificationAction.Archive), emptyList()).validateSummary()
    }

    private fun createNotificationHelper(): NotificationHelper {
        return mock {
            on { createNotificationBuilder(eq(accountId), any(), any()) } doReturn builder
        }
    }

    private fun createNotificationActionCreator(): NotificationActionCreator {
        val pendingIntent = mock<PendingIntent>()
        return mock {
            on { createViewMessagePendingIntent(any()) } doReturn pendingIntent
            on { createDismissMessagePendingIntent(any()) } doReturn pendingIntent
        }
    }

    private fun createBaseNotificationData(): BaseNotificationData {
        return BaseNotificationData(
            accountId = accountId,
            accountName = "Account name",
            messagesNotificationChannelVersion = 1,
            groupKey = "group",
            color = 0,
            newMessagesCount = 1,
            lockScreenNotificationData = LockScreenNotificationData.None,
            appearance = NotificationAppearance(
                ringtone = null,
                vibrationPattern = null,
                ledColor = null,
            ),
        )
    }

    private fun createSingleNotificationData(): SingleNotificationData {
        return SingleNotificationData(
            notificationId = 23,
            isSilent = true,
            timestamp = 9000,
            content = NotificationContent(
                messageReference = MessageReference(accountId, 1, "uid"),
                sender = Address("alice@example.com", "Alice"),
                subject = "Subject",
                preview = "Preview",
                summary = "Summary",
            ),
            actionPlan = NotificationActionPlan(emptyList(), emptyList()),
            addLockScreenNotification = false,
        )
    }

    private class TestAvatarNotificationResourceProvider :
        NotificationResourceProvider by TestNotificationResourceProvider() {
        var avatarCalls = 0

        override fun avatar(address: Address): Bitmap? {
            avatarCalls += 1
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
    }

    private class FakeNotificationPreferenceManager : NotificationPreferenceManager {
        private val prefs = MutableStateFlow(NotificationPreference())

        override fun save(config: NotificationPreference) = Unit

        override fun getConfig(): NotificationPreference = prefs.value

        override fun getConfigFlow(): Flow<NotificationPreference> = prefs

        fun setShowContactPictureInNotification(isEnabled: Boolean) {
            prefs.update { it.copy(isShowContactPictureInNotification = isEnabled) }
        }
    }
}
