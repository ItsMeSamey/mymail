package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsValidator
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsValidator
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.smallthingz.ui.MaterialActionButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ServerConfigurationRoutesTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun ViewGroup.editor(label: Int): EditText {
        val node = descendants.filterIsInstance<TextView>().single { it.text.toString() == context.getString(label) && it.labelFor != View.NO_ID }
        return findViewById(node.labelFor)
    }

    private fun ViewGroup.next() = descendants.filterIsInstance<MaterialActionButton>().single {
        it.contentDescription == context.getString(R.string.account_common_button_next)
    }.performClick()

    @Test
    fun incomingRetainsDraftAcrossSecurityAndProtocolChangesThenValidatesAndSubmits() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val repo = InMemoryAccountStateRepository()
            val vm = IncomingServerSettingsViewModel(mode = InteractionMode.Create,
                validator = IncomingServerSettingsValidator(), accountStateRepository = repo)
            var advanced = 0
            val form = IncomingServerSettingsScreen(activity, activity, { advanced++ }, {}, vm) as ViewGroup
            activity.setContentView(form)
            idle()
            val server = form.editor(R.string.account_server_settings_server_label)
            assertTrue(form.next())
            idle()
            assertNotNull(vm.state.value.server.error)
            assertTrue(server.isFocused)
            server.setText("imap.example.invalid")
            form.editor(R.string.account_server_settings_username_label).setText("fixture")
            form.editor(R.string.account_server_settings_password_input_label).setText("fixture-password")
            vm.event(IncomingServerSettingsContract.Event.AuthenticationTypeChanged(AuthenticationType.OAuth2))
            idle()
            assertFalse(form.editor(R.string.account_server_settings_password_input_label).isShown)
            vm.event(IncomingServerSettingsContract.Event.ProtocolTypeChanged(IncomingProtocolType.POP3))
            idle()
            assertTrue(form.editor(R.string.account_server_settings_password_input_label).isShown)
            assertEquals("995", form.editor(R.string.account_server_settings_port_label).text.toString())
            vm.event(IncomingServerSettingsContract.Event.SecurityChanged(ConnectionSecurity.StartTLS))
            idle()
            assertEquals("110", form.editor(R.string.account_server_settings_port_label).text.toString())
            assertTrue(form.next())
            idle()
            assertEquals(1, advanced)
            assertEquals("imap.example.invalid", repo.getState().incomingServerSettings?.host)
        }
    }

    @Test
    @Config(qualifiers = "fr")
    fun multilineUsernameFocusesTheFieldAndAllowsCorrection() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val repo = InMemoryAccountStateRepository()
            val vm = OutgoingServerSettingsViewModel(mode = InteractionMode.Create,
                validator = OutgoingServerSettingsValidator(), accountStateRepository = repo)
            var advanced = 0
            val form = OutgoingServerSettingsScreen(activity, activity, { advanced++ }, {}, vm) as ViewGroup
            activity.setContentView(form)
            idle()

            val username = form.editor(R.string.account_server_settings_username_label)
            val server = form.editor(R.string.account_server_settings_server_label)
            assertEquals(1, username.maxLines)
            assertEquals(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT, username.imeOptions)
            val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture", "first\r\nsecond"))
            username.requestFocus()
            assertTrue(username.onTextContextMenuItem(android.R.id.paste))
            assertEquals("first\r\nsecond", vm.state.value.username.value)
            form.editor(R.string.account_server_settings_password_input_label).setText("fixture")
            assertTrue(form.next())
            idle()
            assertTrue(server.isFocused)
            server.setText("smtp.example.invalid")
            assertTrue(form.next())
            idle()
            assertTrue(username.isFocused)
            val message = activity.getString(R.string.account_server_settings_validation_error_username_line_break)
            assertTrue(form.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == message })
            assertEquals(message, username.createAccessibilityNodeInfo().error?.toString())
            assertNull(repo.getState().outgoingServerSettings)
            assertEquals(0, advanced)

            username.setText(" fixture ")
            assertTrue(form.next())
            idle()
            assertEquals(1, advanced)
            assertNull(vm.state.value.username.error)
            assertEquals("fixture", repo.getState().outgoingServerSettings?.username)
        }
    }

    @Test
    fun hiddenClientIdentityProfileStaysHiddenWhenTheRetainedSelectorRefreshes() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val vm = IncomingServerSettingsViewModel(mode = InteractionMode.Create,
                validator = IncomingServerSettingsValidator(), accountStateRepository = InMemoryAccountStateRepository())
            val form = IncomingServerSettingsScreen(activity, activity, {}, {}, vm, onConnectionInvalid = {}) as ViewGroup
            activity.setContentView(form)
            idle()
            val profile = form.descendants.filterIsInstance<NativeServerChoiceField<*>>().single()
            fun sendClientInfo(enabled: Boolean) {
                vm.event(IncomingServerSettingsContract.Event.ImapSendClientInfoChanged(enabled))
                idle()
            }
            sendClientInfo(true)
            assertTrue(profile.isShown)
            sendClientInfo(false)
            assertFalse(profile.isShown)
            form.dispatchConfigurationChanged(activity.resources.configuration)
            assertFalse(profile.isShown)
            sendClientInfo(true)
            assertTrue(profile.isShown)
        }
    }

    @Test
    fun outgoingFailureOffersRetryAndRestoresTheSameEditors() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val repo = InMemoryAccountStateRepository()
            var calls = 0
            val vm = object : OutgoingServerSettingsViewModel(mode = InteractionMode.Edit,
                validator = OutgoingServerSettingsValidator(), accountStateRepository = repo) {
                override fun loadAccountState() {
                    if (++calls == 1) updateState { it.copy(loadState = ServerSettingsLoadState.Failed) }
                    else super.loadAccountState()
                }
            }
            val form = OutgoingServerSettingsScreen(activity, activity, {}, {}, vm) as ViewGroup
            activity.setContentView(form)
            idle()
            val server = form.editor(R.string.account_server_settings_server_label)
            assertFalse(server.isShown)
            val retry = form.descendants.filterIsInstance<MaterialActionButton>().single {
                it.contentDescription == activity.getString(R.string.account_server_validation_retry)
            }
            assertTrue(retry.performClick())
            idle()
            assertEquals(2, calls)
            assertEquals(ServerSettingsLoadState.Ready, vm.state.value.loadState)
            assertTrue(server === form.editor(R.string.account_server_settings_server_label))
            assertTrue(server.isShown)
        }
    }

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h426dp")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun outgoingHidesUnusedCredentialsAndAbandonsWithoutSaving() {
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val repo = InMemoryAccountStateRepository()
            activity.setTheme(R.style.Theme_Email_Dark)
            val previousScale = activity.resources.configuration.fontScale
            org.robolectric.RuntimeEnvironment.setFontScale(2f)
            try {
                val vm = OutgoingServerSettingsViewModel(mode = InteractionMode.Create,
                    validator = OutgoingServerSettingsValidator(), accountStateRepository = repo)
                var backs = 0
                val form = OutgoingServerSettingsScreen(activity, activity, {}, { backs++ }, vm) as ViewGroup
                form.layoutDirection = View.LAYOUT_DIRECTION_RTL
                activity.setContentView(form)
                idle()
                val server = form.editor(R.string.account_server_settings_server_label)
                server.setText("smtp.example.invalid")
                vm.event(OutgoingServerSettingsContract.Event.AuthenticationTypeChanged(AuthenticationType.None))
                vm.event(OutgoingServerSettingsContract.Event.SecurityChanged(ConnectionSecurity.StartTLS))
                idle()
                assertEquals("587", form.editor(R.string.account_server_settings_port_label).text.toString())
                assertFalse(form.editor(R.string.account_server_settings_username_label).isShown)
                assertFalse(form.editor(R.string.account_server_settings_password_input_label).isShown)
                vm.event(OutgoingServerSettingsContract.Event.SecurityChanged(ConnectionSecurity.TLS))
                idle()
                assertEquals("465", form.editor(R.string.account_server_settings_port_label).text.toString())
                val back = form.descendants.filterIsInstance<NativeToolbarBackAction>().single()
                assertNotNull(back.drawable)
                assertTrue(back.width > 0 && back.height > 0)
                val footer = form.descendants.filterIsInstance<MaterialActionButton>().single { it.isShown }
                assertTrue(footer.width > 0 && footer.height > 0)
                System.getenv("MAIL_SERVER_FORM_FRAME")?.let { destination ->
                    val image = android.graphics.Bitmap.createBitmap(form.width, form.height, android.graphics.Bitmap.Config.ARGB_8888)
                    form.draw(android.graphics.Canvas(image))
                    java.io.File(destination).outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
                assertTrue(back.performClick())
                idle()
                assertEquals(1, backs)
                assertNull(repo.getState().outgoingServerSettings)
            } finally {
                org.robolectric.RuntimeEnvironment.setFontScale(previousScale)
            }
        }
    }
}
