package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Bundle
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.FakeOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.core.validation.input.StringInputField
import kotlin.test.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class RetailServerEditorFocusTest {
    private val privateLabelIds = setOf(
        R.string.account_server_settings_server_label,
        R.string.account_server_settings_port_label,
        R.string.account_server_settings_username_label,
        R.string.account_server_settings_password_input_label,
    )

    @Suppress("DEPRECATION")
    private fun show(activity: FragmentActivity, username: String, secret: String): List<EditText> {
        val original = activity.resources
        val packed = object : Resources(original.assets, original.displayMetrics, original.configuration) {
            override fun getResourceEntryName(id: Int): String =
                if (id in privateLabelIds) "0_resource_name_obfuscated" else super.getResourceEntryName(id)
        }
        val context = object : ContextWrapper(activity) {
            override fun getResources(): Resources = packed
        }
        val model = FakeOutgoingServerSettingsViewModel(InteractionMode.Edit, OutgoingServerSettingsContract.State(
            server = StringInputField("smtp.example.invalid"), username = StringInputField(username),
            password = StringInputField(secret),
        ))
        val form = OutgoingServerSettingsScreen(context, activity, {}, {}, model) as ViewGroup
        activity.setContentView(form)
        shadowOf(Looper.getMainLooper()).idle()
        // The form itself must see the same collided names as the compressed retail resource table.
        assertEquals(setOf("0_resource_name_obfuscated"), privateLabelIds.map(form.resources::getResourceEntryName).toSet())
        return form.descendants.filterIsInstance<EditText>().toList()
    }

    @Test
    fun collapsedLabelsRestoreUsernameAndPasswordSeparately() {
        val userState = Bundle()
        val secretState = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { first ->
            val username = show(first.get(), "first@example.invalid", "first-fixture").single { it.text.toString() == "first@example.invalid" }
            assertTrue(username.requestFocus())
            username.setSelection(3, 8)
            first.saveInstanceState(userState)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).setup(userState).visible().use { second ->
            val editors = show(second.get(), "short", "second-fixture")
            val username = editors.single { it.text.toString() == "short" }
            assertTrue(username.isFocused)
            assertEquals(3, username.selectionStart)
            assertEquals(5, username.selectionEnd)
            val secret = editors.single { it.text.toString() == "second-fixture" }
            assertTrue(secret.requestFocus())
            secret.setSelection(4)
            second.saveInstanceState(secretState)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).setup(secretState).visible().use { third ->
            val secret = show(third.get(), "other", "a-new-fixture").single { it.text.toString() == "a-new-fixture" }
            assertTrue(secret.isFocused)
            assertTrue(secret.transformationMethod is PasswordTransformationMethod)
            assertFalse(secret.selectionStart == 4 && secret.selectionEnd == 4)
        }
    }

    @Test
    fun ambiguousLegacyFieldCannotApplyItsCursorToTheServer() {
        val legacy = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { original ->
            original.get().savedStateRegistry.registerSavedStateProvider("server-editor-focus/outgoing") {
                Bundle().apply {
                    putString("field", "0_resource_name_obfuscated")
                    putInt("start", 1)
                    putInt("end", 3)
                }
            }
            original.saveInstanceState(legacy)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).setup(legacy).visible().use { restored ->
            val server = show(restored.get(), "user", "test-fixture").single { it.text.toString() == "smtp.example.invalid" }
            assertFalse(server.isFocused && server.selectionStart == 1 && server.selectionEnd == 3)
        }
    }
}
