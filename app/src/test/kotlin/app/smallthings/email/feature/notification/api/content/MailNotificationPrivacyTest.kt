package app.smallthings.email.feature.notification.api.content

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.notification.api.NotificationChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MailNotificationPrivacyTest {
    @Before
    fun provideNotificationResources() {
        startKoin { androidContext(ApplicationProvider.getApplicationContext()) }
    }

    @After
    fun releaseNotificationResources() {
        stopKoin()
    }

    private val accountId = AccountIdFactory.create()

    @Test
    fun `fetching public metadata excludes account and folder ticker`() {
        val privateNotification = MailNotification.Fetching(
            accountId = accountId,
            title = "Checking mail",
            accessibilityText = "Secret Account:Secret Folder",
            contentText = "Secret Account:Secret Folder",
            channel = NotificationChannel.Miscellaneous(accountId),
        )

        val publicNotification = privateNotification.asLockscreenNotification().notification
        assertEquals("Checking mail", publicNotification.title)
        assertEquals("Checking mail", publicNotification.accessibilityText)
        assertNull(publicNotification.contentText)
    }

    @Test
    fun `sending public metadata excludes account ticker`() {
        val privateNotification = MailNotification.Sending(
            accountId = accountId,
            title = "Sending mail",
            accessibilityText = "Sending Secret Account",
            contentText = "Secret Account",
            channel = NotificationChannel.Miscellaneous(accountId),
        )

        val publicNotification = privateNotification.asLockscreenNotification().notification
        assertEquals("Sending mail", publicNotification.title)
        assertEquals("Sending mail", publicNotification.accessibilityText)
        assertNull(publicNotification.contentText)
    }

    @Test
    fun `certificate public title excludes account name`() = runTest {
        val privateNotification = CertificateErrorNotification(
            accountId = accountId,
            accountDisplayName = "Secret Account",
            accountNumber = 42,
            isIncomingServerError = true,
        )

        val publicNotification = privateNotification.asLockscreenNotification().notification
        assertTrue(privateNotification.title.contains("Secret Account"))
        assertEquals(privateNotification.lockScreenTitle, publicNotification.title)
        assertFalse(publicNotification.title.contains("Secret Account"))
        assertFalse(publicNotification.accessibilityText.contains("Secret Account"))
    }
}
