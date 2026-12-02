package app.smallthings.email.legacy.resources

import android.content.Intent
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import android.os.LocaleList
import app.smallthings.email.android.R
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class SharedMailLabelsTest {
    @Suppress("DEPRECATION")
    @Test
    fun launcherIconAndExternalLayoutsStillResolveByTheirPublishedNames() {
        val app = RuntimeEnvironment.getApplication()
        val resources = app.resources
        val icon = Intent.ShortcutIconResource.fromContext(app, R.drawable.ic_app_logo)
        assertThat(icon.resourceName).isEqualTo(resources.getResourceName(R.drawable.ic_app_logo))
        assertThat(resources.getIdentifier(icon.resourceName, null, null)).isEqualTo(R.drawable.ic_app_logo)

        val namedLayouts = mapOf(
            "unread_widget_layout" to R.layout.unread_widget_layout,
            "message_list_widget_list_item" to R.layout.message_list_widget_list_item,
            "message_list_widget_list_item_loading" to R.layout.message_list_widget_list_item_loading,
        )
        for ((name, id) in namedLayouts) {
            val packageName = resources.getResourcePackageName(id)
            val published = resources.getIdentifier(name, "layout", packageName)
            assertThat(published).isEqualTo(id)
            resources.getLayout(published).use { it.advanceToRoot() }
        }
        val pathResource = R.xml.migration_qrcode_file_provider_paths
        val provider = resources.getIdentifier(
            "migration_qrcode_file_provider_paths", "xml", resources.getResourcePackageName(pathResource),
        )
        assertThat(provider).isEqualTo(pathResource)
        resources.getXml(provider).use { parser ->
            parser.advanceToRoot()
            assertThat(parser.name).isEqualTo("paths")
        }
    }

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

    private fun XmlResourceParser.advanceToRoot() {
        while (eventType != XmlPullParser.START_TAG && eventType != XmlPullParser.END_DOCUMENT) next()
        assertThat(eventType).isEqualTo(XmlPullParser.START_TAG)
    }
}
