package app.smallthings.email.legacy.ui.messagedetails

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.mailstore.MessageDate
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class MessageDetailsDateTest {
    @Test
    fun retainedDateBindsUsingTheRecreatedViewsLanguage() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val date = Date(1_734_264_000_000)
        val value = MessageDate.ValidDate(date)
        val labels = listOf(Locale.US, Locale.FRANCE).map { locale ->
            val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
            val label = value.label(context.resources)
            assertThat(label).isEqualTo(DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM, locale).format(date))
            label
        }
        assertThat(labels.first()).isNotEqualTo(labels.last())
    }
}
