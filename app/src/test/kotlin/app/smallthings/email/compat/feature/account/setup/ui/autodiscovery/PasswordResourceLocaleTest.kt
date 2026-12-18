package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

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
class PasswordResourceLocaleTest {
    @Test
    fun latvian() = checkLabels("lv", listOf("Parole", "Rādīt paroli", "Slēpt paroli"))

    @Test
    fun bokmal() = checkLabels("nb", listOf("Passord", "Vis passord", "Skjul passord"))

    @Test
    fun bokmalNorway() = checkLabels("nb-NO", listOf("Passord", "Vis passord", "Skjul passord"))

    private fun checkLabels(tag: String, expected: List<String>) {
        val application = RuntimeEnvironment.getApplication()
        val configuration = Configuration(application.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(tag))
        val context = application.createConfigurationContext(configuration)
        assertEquals(tag, context.resources.configuration.locales[0].toLanguageTag())
        val setup = listOf(
            R.string.account_setup_native_password,
            R.string.account_setup_native_show_password,
            R.string.account_setup_native_hide_password,
        )
        val server = listOf(
            R.string.account_server_settings_password_input_label,
            R.string.account_server_settings_password_show_action,
            R.string.account_server_settings_password_hide_action,
        )
        assertEquals(expected, setup.map { context.getString(it) })
        assertEquals(expected, server.map { context.getString(it) })
    }
}
