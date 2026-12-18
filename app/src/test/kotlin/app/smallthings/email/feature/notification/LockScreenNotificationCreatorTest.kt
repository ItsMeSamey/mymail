package app.smallthings.email.legacy.notification

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

@Config(sdk = [28])
class LockScreenNotificationCreatorTest : RobolectricTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resourceProvider = object : NotificationResourceProvider by TestNotificationResourceProvider() {
        override val iconNewMail: Int = android.R.drawable.ic_dialog_email
    }
    private val creator = LockScreenNotificationCreator(
        notificationHelper = mock {
            on { createNotificationBuilder(any(), any(), any()) } doAnswer {
                NotificationCompat.Builder(context, "test-mail")
            }
        },
        resourceProvider = resourceProvider,
    )

    @Test
    fun `every legacy visibility mode produces private content and a count-only public version`() {
        val legacyModes = listOf(
            LockScreenNotificationData.None,
            LockScreenNotificationData.AppName,
            LockScreenNotificationData.Public,
            LockScreenNotificationData.MessageCount,
            LockScreenNotificationData.SenderNames("Secret Sender"),
        )
        for (mode in legacyModes) {
            val builder = NotificationCompat.Builder(context, "test-mail")
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Secret Sender")
                .setContentText("Secret subject")
                .setSubText("Secret account")
                .setTicker("Secret ticker")
                .setLargeIcon(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
                .setStyle(NotificationCompat.BigTextStyle().bigText("Secret body"))
                .addPerson("mailto:secret@example.invalid")
                .addAction(0, "Delete Secret Sender", null)

            creator.configureLockScreenNotification(builder, createBaseNotificationData(mode))
            val full = builder.build()
            val redacted = requireNotNull(full.publicVersion)

            assertEquals(NotificationCompat.VISIBILITY_PRIVATE, full.visibility)
            assertEquals("Secret Sender", full.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals(NotificationCompat.VISIBILITY_PUBLIC, redacted.visibility)
            assertEquals(23, redacted.number)
            assertEquals("23 new messages", redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(redacted.tickerText)
            assertNull(redacted.largeIcon)
            assertNull(redacted.getLargeIcon())
            assertNull(redacted.contentIntent)
            assertNull(redacted.deleteIntent)
            assertNull(redacted.fullScreenIntent)
            assertTrue(redacted.actions.isNullOrEmpty())
            for (key in listOf(
                Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_TEXT_LINES, Notification.EXTRA_PEOPLE, Notification.EXTRA_PEOPLE_LIST,
            )) {
                assertNull("Private notification value leaked: $key", redacted.extras.get(key))
            }
            assertFalse(redacted.extras.toString().contains("Secret"))
            assertFalse(redacted.extras.toString().contains("secret@example.invalid"))
        }
    }

    private fun createBaseNotificationData(mode: LockScreenNotificationData) = BaseNotificationData(
        accountId = AccountIdFactory.create(),
        accountName = "Secret account",
        messagesNotificationChannelVersion = 1,
        groupKey = "private-group",
        color = 0,
        newMessagesCount = 23,
        lockScreenNotificationData = mode,
        appearance = NotificationAppearance(null, null, null),
    )
}
