package app.smallthings.email.legacy

import android.app.NotificationManager
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Config(application = ReaderTestApp::class, sdk = [28])
class ReaderTestAppStartupTest : LegacyMailRobolectricTest() {
    @Test
    fun startupCreatesTheSharedNotificationChannelsForAnEmptyAccountList() {
        val notifications = RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java)

        assertNotNull(notifications.getNotificationChannel("push"))
        assertNotNull(notifications.getNotificationChannel("misc"))
    }
}
