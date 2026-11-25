package app.smallthings.email.feature.notification.impl.receiver

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.feature.notification.api.content.SystemNotification
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.impl.DefaultNotificationRegistry
import app.smallthings.email.feature.notification.impl.ui.action.AndroidNotificationAction
import app.smallthings.email.feature.notification.impl.ui.action.NotificationActionCreator
import app.smallthings.email.feature.notification.testing.fake.FakeSystemOnlyNotification
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidSystemNotificationIsolationTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val platform = application.getSystemService(NotificationManager::class.java)
    private val notification = FakeSystemOnlyNotification(
        title = "Current error",
        icon = NotificationIcon(systemNotificationIcon = android.R.drawable.ic_dialog_info),
    )

    @Test
    fun modernNotificationAndDismissalPreserveLegacyForegroundNotificationWithSameId() = runTest {
        val notifier = createNotifier()
        postLegacyNotification()

        val id = notifier.show(notification)

        assertEquals(1, id.value)
        assertEquals(2, shadowOf(platform).allNotifications.size)
        assertEquals("Legacy sync", legacyTitle())
        notifier.dismiss(id)
        assertEquals(1, shadowOf(platform).allNotifications.size)
        assertEquals("Legacy sync", legacyTitle())
    }

    @Test
    fun cancellingLegacyForegroundNotificationPreservesModernNotificationWithSameId() = runTest {
        val notifier = createNotifier()
        postLegacyNotification()
        val id = notifier.show(notification)

        platform.cancel(1)

        val remaining = shadowOf(platform).allNotifications
        assertEquals(1, remaining.size)
        assertEquals("Current error", remaining.single().extras.getString(Notification.EXTRA_TITLE))
        notifier.dismiss(id)
        assertEquals(0, shadowOf(platform).allNotifications.size)
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    @Test
    fun postedNotificationKeepsItsUtcInstantAndAccessibleTitleInAnotherTimeZone() = runTest {
        val previous = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
            createNotifier().show(notification)
            val posted = shadowOf(platform).allNotifications.single()
            assertEquals(notification.title, posted.tickerText)
            assertEquals(notification.createdAt.toInstant(TimeZone.UTC).toEpochMilliseconds(), posted.`when`)
        } finally {
            java.util.TimeZone.setDefault(previous)
        }
    }

    private fun createNotifier(): AndroidSystemNotificationNotifier {
        platform.createNotificationChannel(
            NotificationChannel(notification.channel.id, "Test notifications", NotificationManager.IMPORTANCE_DEFAULT),
        )
        return AndroidSystemNotificationNotifier(
            logger = TestLogger(),
            applicationContext = application,
            notificationRegistry = DefaultNotificationRegistry(Dispatchers.Unconfined),
            notificationActionCreator = object : NotificationActionCreator<SystemNotification> {
                override suspend fun create(
                    notification: SystemNotification,
                    action: NotificationAction,
                ) = AndroidNotificationAction(icon = null, title = null, pendingIntent = null)
            },
        )
    }

    private fun postLegacyNotification() {
        platform.notify(
            1,
            NotificationCompat.Builder(application, notification.channel.id)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Legacy sync")
                .build(),
        )
    }

    private fun legacyTitle(): String? =
        checkNotNull(shadowOf(platform).getNotification(1)).extras.getString(Notification.EXTRA_TITLE)
}
