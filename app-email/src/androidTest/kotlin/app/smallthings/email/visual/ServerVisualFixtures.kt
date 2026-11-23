package app.smallthings.email.visual

import android.view.View
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract as OAuth
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthView
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract as Incoming
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract as Outgoing
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Actual production forms with static contract implementations: no backend, persistence or effects. */
internal object ServerVisualFixtures {
    val ids = setOf("server-incoming", "server-outgoing", "oauth-signin", "oauth-google-signin", "oauth-browser-error")
    val permittedEditableValues = setOf("imap.example.invalid", "smtp.example.invalid", "preview@example.invalid", "993", "465")

    fun create(host: FragmentActivity, id: String): View = when (id) {
        "server-incoming" -> IncomingServerSettingsScreen(
            context = host,
            lifecycleOwner = host,
            onNext = {},
            onBack = {},
            viewModel = IncomingFixtureVm(Incoming.State(
                protocolType = IncomingProtocolType.IMAP,
                server = StringInputField(value = "imap.example.invalid"),
                security = ConnectionSecurity.TLS,
                port = NumberInputField(value = 993L),
                authenticationType = AuthenticationType.PasswordCleartext,
                username = StringInputField(value = "preview@example.invalid"),
                password = StringInputField(value = ""),
                imapAutodetectNamespaceEnabled = true,
                imapUseCompression = true,
                imapSendClientInfo = true,
            )),
        )
        "server-outgoing" -> OutgoingServerSettingsScreen(
            context = host,
            lifecycleOwner = host,
            onNext = {},
            onBack = {},
            viewModel = OutgoingFixtureVm(Outgoing.State(
                server = StringInputField(value = "smtp.example.invalid"),
                security = ConnectionSecurity.TLS,
                port = NumberInputField(value = 465L),
                authenticationType = AuthenticationType.PasswordCleartext,
                username = StringInputField(value = "preview@example.invalid"),
                password = StringInputField(value = ""),
            )),
        )
        "oauth-signin", "oauth-google-signin", "oauth-browser-error" -> AccountOAuthView(
            context = host,
            lifecycleOwner = host,
            onOAuthResult = {},
            viewModel = OAuthFixtureVm(OAuth.State(
                hostname = "imap.example.invalid",
                emailAddress = "preview@example.invalid",
                isGoogleSignIn = id == "oauth-google-signin",
                isLoading = false,
                error = if (id == "oauth-browser-error") OAuth.Error.BrowserNotAvailable else null,
            )),
        )
        else -> error("Unsupported server/OAuth renderer fixture.")
    }

    private class IncomingFixtureVm(initial: Incoming.State) : Incoming.ViewModel {
        override val mode = InteractionMode.Create
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<Incoming.Effect>()
        override fun event(event: Incoming.Event) = Unit
    }

    private class OutgoingFixtureVm(initial: Outgoing.State) : Outgoing.ViewModel {
        override val mode = InteractionMode.Create
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<Outgoing.Effect>()
        override fun event(event: Outgoing.Event) = Unit
    }

    private class OAuthFixtureVm(initial: OAuth.State) : OAuth.ViewModel {
        override val attemptId = "visual-fixture"
        override fun invalidate() = Unit
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<OAuth.Effect>()
        override fun event(event: OAuth.Event) = Unit
        override fun initState(state: OAuth.State) { this.state.value = state }
    }
}
