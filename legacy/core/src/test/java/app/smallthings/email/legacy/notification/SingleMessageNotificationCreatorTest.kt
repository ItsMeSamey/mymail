package app.smallthings.email.legacy.notification

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.Address
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import app.smallthings.email.core.android.testing.MockHelper.mockBuilder
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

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
            actions = emptyList(),
            wearActions = emptyList(),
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
