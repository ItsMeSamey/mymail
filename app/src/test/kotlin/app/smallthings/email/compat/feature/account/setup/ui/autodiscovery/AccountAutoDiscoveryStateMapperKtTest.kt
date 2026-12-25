package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.content.res.Configuration
import app.smallthings.email.android.R
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType as AutoDiscoveryAuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity as AutoDiscoveryConnectionSecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.toIncomingServerSettingsState
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.toOutgoingServerSettingsState
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract
import app.smallthings.email.compat.feature.account.setup.ui.options.display.toDisplayOptionsState
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class AccountAutoDiscoveryStateMapperKtTest {

    @Test
    fun `should map to empty AccountState when empty`() {
        val accountState = EMPTY_STATE.toAccountState()

        assertThat(accountState).isEqualTo(
            AccountState(
                emailAddress = "",
                incomingServerSettings = null,
                outgoingServerSettings = null,
                authorizationState = null,
                displayOptions = null,
                syncOptions = null,
            ),
        )
    }

    @Test
    fun `should map to default IncomingConfigState when empty`() {
        val incomingConfigState = EMPTY_STATE.toAccountState().toIncomingServerSettingsState()

        assertThat(incomingConfigState).isEqualTo(IncomingServerSettingsContract.State())
    }

    @Test
    fun `should map to IncomingConfigState when no AutoDiscovery`() {
        val incomingConfigState = EMAIL_PASSWORD_STATE.toAccountState().toIncomingServerSettingsState()

        assertThat(incomingConfigState).isEqualTo(
            IncomingServerSettingsContract.State(
                username = StringInputField(value = EMAIL_ADDRESS),
                server = StringInputField(value = ".example.com"),
            ),
        )
    }

    @Test
    fun `should map to IncomingConfigState when AutoDiscovery`() {
        val incomingConfigState = AUTO_DISCOVERY_STATE.toAccountState().toIncomingServerSettingsState()

        assertThat(incomingConfigState).isEqualTo(
            IncomingServerSettingsContract.State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(value = AUTO_DISCOVERY_HOSTNAME.value),
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = AUTO_DISCOVERY_PORT_IMAP.value.toLong()),
                authenticationType = AuthType.CRAM_MD5,
                username = StringInputField(value = AUTO_DISCOVERY_USERNAME),
                password = StringInputField(value = PASSWORD),
            ),
        )
    }

    @Test
    fun `should map to empty username IncomingConfigState when AutoDiscovery empty username`() {
        val incomingConfigState = AUTO_DISCOVERY_STATE_USERNAME_EMPTY.toAccountState().toIncomingServerSettingsState()

        assertThat(incomingConfigState).isEqualTo(
            IncomingServerSettingsContract.State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(value = AUTO_DISCOVERY_HOSTNAME.value),
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = AUTO_DISCOVERY_PORT_IMAP.value.toLong()),
                authenticationType = AuthType.CRAM_MD5,
                username = StringInputField(value = ""),
                password = StringInputField(value = PASSWORD),
            ),
        )
    }

    @Test
    fun `should map to OutgoingConfigState when empty`() {
        val outgoingConfigState = EMPTY_STATE.toAccountState().toOutgoingServerSettingsState()

        assertThat(outgoingConfigState).isEqualTo(OutgoingServerSettingsContract.State())
    }

    @Test
    fun `should map to OutgoingConfigState when no AutoDiscovery`() {
        val outgoingConfigState = EMAIL_PASSWORD_STATE.toAccountState().toOutgoingServerSettingsState()

        assertThat(outgoingConfigState).isEqualTo(
            OutgoingServerSettingsContract.State(
                username = StringInputField(value = EMAIL_ADDRESS),
                server = StringInputField(value = ".example.com"),
            ),
        )
    }

    @Test
    fun `should map to OutgoingConfigState when AutoDiscovery`() {
        val outgoingConfigState = AUTO_DISCOVERY_STATE.toAccountState().toOutgoingServerSettingsState()

        assertThat(outgoingConfigState).isEqualTo(
            OutgoingServerSettingsContract.State(
                server = StringInputField(value = AUTO_DISCOVERY_HOSTNAME.value),
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = AUTO_DISCOVERY_PORT_SMTP.value.toLong()),
                authenticationType = AuthType.CRAM_MD5,
                username = StringInputField(value = AUTO_DISCOVERY_USERNAME),
                password = StringInputField(value = PASSWORD),
            ),
        )
    }

    @Test
    fun `should map to empty username OutgoingConfigState when AutoDiscovery empty username`() {
        val outgoingConfigState = AUTO_DISCOVERY_STATE_USERNAME_EMPTY.toAccountState().toOutgoingServerSettingsState()

        assertThat(outgoingConfigState).isEqualTo(
            OutgoingServerSettingsContract.State(
                server = StringInputField(value = AUTO_DISCOVERY_HOSTNAME.value),
                security = ConnectionSecurity.STARTTLS_REQUIRED,
                port = NumberInputField(value = AUTO_DISCOVERY_PORT_SMTP.value.toLong()),
                authenticationType = AuthType.CRAM_MD5,
                username = StringInputField(value = ""),
                password = StringInputField(value = PASSWORD),
            ),
        )
    }

    @Test
    fun `should map to OptionsState when empty`() {
        val optionsState = EMPTY_STATE.toAccountState().toDisplayOptionsState()

        assertThat(optionsState).isEqualTo(DisplayOptionsContract.State())
    }

    @Test
    fun `should map to OptionsState when email and password set`() {
        val optionsState = EMAIL_PASSWORD_STATE.toAccountState().toDisplayOptionsState()

        assertThat(optionsState).isEqualTo(
            DisplayOptionsContract.State(
                accountName = StringInputField(value = EMAIL_ADDRESS),
            ),
        )
    }

    @Test
    fun `manual server screens use only the domain of a complete mailbox`() {
        val cases = listOf(
            "partial" to "", "local@" to "", "@example.org" to "", "local@two@example.org" to "",
            "alice+tag@Mail.Example" to ".Mail.Example", "\"team@office\"@example.org" to ".example.org",
        )
        for ((address, suffix) in cases) {
            val account = EMAIL_PASSWORD_STATE.copy(emailAddress = StringInputField(value = address)).toAccountState()
            assertThat(account.toIncomingServerSettingsState().server.value).isEqualTo(suffix)
            assertThat(account.toOutgoingServerSettingsState().server.value).isEqualTo(suffix)
        }
    }

    private companion object {
        const val EMAIL_ADDRESS = "test@example.com"
        const val PASSWORD = "password"

        val AUTO_DISCOVERY_HOSTNAME = "incoming.example.com".toHostname()
        val AUTO_DISCOVERY_PORT_IMAP = 143.toPort()
        val AUTO_DISCOVERY_PORT_SMTP = 587.toPort()
        val AUTO_DISCOVERY_SECURITY = AutoDiscoveryConnectionSecurity.StartTLS
        val AUTO_DISCOVERY_AUTHENTICATION = AutoDiscoveryAuthenticationType.PasswordEncrypted
        const val AUTO_DISCOVERY_USERNAME = "username"

        val EMPTY_STATE = AccountAutoDiscoveryContract.State()

        val EMAIL_PASSWORD_STATE = AccountAutoDiscoveryContract.State(
            emailAddress = StringInputField(value = EMAIL_ADDRESS),
            password = StringInputField(value = PASSWORD),
        )

        val AUTO_DISCOVERY_STATE = EMAIL_PASSWORD_STATE.copy(
            autoDiscoverySettings = AutoDiscoveryResult.Settings(
                incomingServerSettings = ImapServerSettings(
                    hostname = AUTO_DISCOVERY_HOSTNAME,
                    port = AUTO_DISCOVERY_PORT_IMAP,
                    connectionSecurity = AUTO_DISCOVERY_SECURITY,
                    authenticationTypes = listOf(AUTO_DISCOVERY_AUTHENTICATION),
                    username = AUTO_DISCOVERY_USERNAME,
                ),
                outgoingServerSettings = SmtpServerSettings(
                    hostname = AUTO_DISCOVERY_HOSTNAME,
                    port = AUTO_DISCOVERY_PORT_SMTP,
                    connectionSecurity = AUTO_DISCOVERY_SECURITY,
                    authenticationTypes = listOf(AUTO_DISCOVERY_AUTHENTICATION),
                    username = AUTO_DISCOVERY_USERNAME,
                ),
                isTrusted = true,
                source = "test",
            ),
        )

        val AUTO_DISCOVERY_STATE_USERNAME_EMPTY = AUTO_DISCOVERY_STATE.copy(
            autoDiscoverySettings = AUTO_DISCOVERY_STATE.autoDiscoverySettings?.copy(
                incomingServerSettings = (
                    AUTO_DISCOVERY_STATE.autoDiscoverySettings.incomingServerSettings as ImapServerSettings
                    ).copy(
                    username = "",
                ),
                outgoingServerSettings = (
                    AUTO_DISCOVERY_STATE.autoDiscoverySettings.outgoingServerSettings as SmtpServerSettings
                    ).copy(
                    username = "",
                ),
            ),
        )
    }
}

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
