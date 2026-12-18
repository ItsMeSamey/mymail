package app.smallthings.email.legacy.notification

import android.app.Application
import android.provider.Settings
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class NotificationChannelSettingsIntentTest {
    @Test
    fun replacingChannelUpdatesRecoveryActionForOnlyItsAccount() {
        val app = RuntimeEnvironment.getApplication()
        val original = requireNotNull(channelSettingsPendingIntent(app, 1, "messages-first-v1"))
        val other = requireNotNull(channelSettingsPendingIntent(app, 2, "messages-other"))
        val current = requireNotNull(channelSettingsPendingIntent(app, 1, "messages-first-v2"))

        assertThat(current).isEqualTo(original)
        current.send()
        val launched = shadowOf(app).nextStartedActivity
        assertThat(launched.action).isEqualTo(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        assertThat(launched.getStringExtra(Settings.EXTRA_APP_PACKAGE)).isEqualTo(app.packageName)
        assertThat(launched.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo("messages-first-v2")
        other.send()
        assertThat(shadowOf(app).nextStartedActivity.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo("messages-other")
    }
}
