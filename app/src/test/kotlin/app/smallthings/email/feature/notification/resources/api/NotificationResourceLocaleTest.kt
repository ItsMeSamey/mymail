package app.smallthings.email.feature.notification.resources.api

import android.content.Context
import android.content.res.Configuration
import app.smallthings.email.android.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class NotificationResourceLocaleTest {
    @Test
    fun `notification labels preserve both shared translations and notification-specific wording`() {
        val context = localizedContext("ru")
        assertEquals(
            context.getString(R.string.notification_action_mark_all_as_read),
            context.notificationString(Res.string.notification_action_mark_all_as_read),
        )
        assertEquals(
            context.getString(R.string.email_notification_notification_authentication_error_title),
            context.notificationString(Res.string.notification_authentication_error_title),
        )
    }

    @Test
    fun `localized plural formatting follows the supplied context`() {
        val context = localizedContext("pl")
        for (count in listOf(1, 2, 5)) {
            assertEquals(
                context.resources.getQuantityString(R.plurals.email_notification_notification_new_messages_title, count, count),
                context.notificationPluralString(Res.plurals.notification_new_messages_title, count, count),
            )
        }
    }

    private fun localizedContext(language: String): Context {
        val application = RuntimeEnvironment.getApplication()
        val configuration = Configuration(application.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return application.createConfigurationContext(configuration)
    }
}
