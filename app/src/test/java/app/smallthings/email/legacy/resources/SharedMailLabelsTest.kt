package app.smallthings.email.legacy.resources

import android.content.res.Configuration
import android.os.LocaleList
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class SharedMailLabelsTest {
    @Test
    fun sharedLabelsFollowTheSameLocaleAndKeepTheirOriginalResourceNames() {
        val app = RuntimeEnvironment.getApplication()
        val labels = listOf(
            R.string.dialog_confirm_spam_cancel_button to R.string.dialog_confirm_mark_all_as_read_cancel_button,
            R.string.dialog_confirm_spam_confirm_button to R.string.dialog_confirm_mark_all_as_read_confirm_button,
            R.string.font_size_message_view_sender to R.string.font_size_message_list_sender,
            R.string.openpgp_sign_only_disable to R.string.openpgp_inline_disable,
            R.string.onboarding_permissions_next_button to R.string.account_common_button_next,
        )
        val languages = app.resources.getStringArray(R.array.supported_languages).toList() + listOf("ar,pl", "zz,ja", "en-GB,de")
        for (tags in languages.filter { it.isNotBlank() }) {
            val config = Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tags.replace('_', '-')))
            }
            val resources = app.createConfigurationContext(config).resources
            for ((alias, original) in labels) {
                assertThat(resources.getText(alias).toString()).isEqualTo(resources.getText(original).toString())
            }
        }
        assertThat(app.resources.getResourceEntryName(R.string.dialog_confirm_spam_confirm_button))
            .isEqualTo("dialog_confirm_spam_confirm_button")
        val polish = Configuration(app.resources.configuration).apply { setLocales(LocaleList.forLanguageTags("pl,en")) }
        val resources = app.createConfigurationContext(polish).resources
        assertThat(resources.getString(R.string.dialog_confirm_spam_confirm_button)).isEqualTo("Tak")
        assertThat(resources.getString(R.string.dialog_confirm_spam_cancel_button)).isEqualTo("Nie")
    }
}
