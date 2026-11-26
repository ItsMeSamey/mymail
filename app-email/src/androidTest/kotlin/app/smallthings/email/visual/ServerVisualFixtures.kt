package app.smallthings.email.visual

import android.content.Context
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract as Discovery
import app.smallthings.email.core.common.provider.BrandNameProvider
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
import kotlinx.coroutines.flow.collect

/** Actual forms with static synthetic data. Only the route fixture connects outgoing Back navigation. */
internal object ServerVisualFixtures {
    val ids = setOf("server-incoming", "server-outgoing", "oauth-signin", "oauth-google-signin", "oauth-browser-error", "setup-email-entry")
    val permittedEditableValues = setOf("imap.example.invalid", "smtp.example.invalid", "preview@example.invalid", "993", "465")

    fun create(
        host: FragmentActivity,
        id: String,
        lifecycleOwner: LifecycleOwner = host,
        onOutgoingBackEvent: (() -> Unit)? = null,
        onOutgoingBack: () -> Unit = {},
    ): View = when (id) {
        "setup-email-entry" -> createEmailEntry(host)
        "server-incoming" -> IncomingServerSettingsScreen(
            context = host,
            lifecycleOwner = lifecycleOwner,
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
            lifecycleOwner = lifecycleOwner,
            onNext = {},
            onBack = onOutgoingBack,
            viewModel = OutgoingFixtureVm(Outgoing.State(
                server = StringInputField(value = "smtp.example.invalid"),
                security = ConnectionSecurity.TLS,
                port = NumberInputField(value = 465L),
                authenticationType = AuthenticationType.PasswordCleartext,
                username = StringInputField(value = "preview@example.invalid"),
                password = StringInputField(value = ""),
            ), onOutgoingBackEvent),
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

    /** Exact module-internal production email stage; reflection is confined to instrumentation. */
    private fun createEmailEntry(host: FragmentActivity): View {
        check(VisualFixtureAdapter.sourceKind == "fork")
        val factory = Class.forName(
            "app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryScreenKt",
        ).getDeclaredMethod(
            "AccountAutoDiscoveryScreen", Context::class.java, LifecycleOwner::class.java,
            Function1::class.java, Function0::class.java, Function0::class.java,
            Discovery.ViewModel::class.java, BrandNameProvider::class.java,
        ).apply { isAccessible = true }
        val onNext: (Discovery.AutoDiscoveryUiResult) -> Unit = {}
        val noAction: () -> Unit = {}
        val brand = object : BrandNameProvider { override val brandName = "Email" }
        return (factory.invoke(null, host, host, onNext, noAction, noAction, DiscoveryFixtureVm(), brand) as View)
            .apply { tag = "SetupEmailEntryFixture" }
    }

    private class DiscoveryFixtureVm : Discovery.ViewModel {
        override val state = MutableStateFlow(Discovery.State(
            configStep = Discovery.ConfigStep.EMAIL_ADDRESS,
            emailAddress = StringInputField(value = ""),
            password = StringInputField(value = ""),
            isLoading = false,
        ))
        override val effect = MutableSharedFlow<Discovery.Effect>()

        override suspend fun collectEffects(onEffect: (Discovery.Effect) -> Unit) {
            effect.collect { onEffect(it) }
        }

        override val oAuthViewModel: OAuth.ViewModel = OAuthFixtureVm(OAuth.State())
        override fun event(event: Discovery.Event) = Unit
        override fun initState(state: Discovery.State) = Unit
    }

    private class IncomingFixtureVm(initial: Incoming.State) : Incoming.ViewModel {
        override val mode = InteractionMode.Create
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<Incoming.Effect>()

        override suspend fun collectEffects(onEffect: (Incoming.Effect) -> Unit) {
            effect.collect { onEffect(it) }
        }

        override fun event(event: Incoming.Event) = Unit
    }

    private class OutgoingFixtureVm(
        initial: Outgoing.State,
        private val onBackEvent: (() -> Unit)?,
    ) : Outgoing.ViewModel {
        override val mode = InteractionMode.Create
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<Outgoing.Effect>(extraBufferCapacity = 1)

        override suspend fun collectEffects(onEffect: (Outgoing.Effect) -> Unit) {
            effect.collect { onEffect(it) }
        }

        override fun event(event: Outgoing.Event) {
            if (event == Outgoing.Event.OnBackClicked && onBackEvent != null) {
                onBackEvent.invoke()
                check(effect.tryEmit(Outgoing.Effect.NavigateBack))
            }
        }
    }

    private class OAuthFixtureVm(initial: OAuth.State) : OAuth.ViewModel {
        override val attemptId = "visual-fixture"
        override fun invalidate() = Unit
        override val state = MutableStateFlow(initial)
        override val effect = MutableSharedFlow<OAuth.Effect>()

        override suspend fun collectEffects(onEffect: (OAuth.Effect) -> Unit) {
            effect.collect { onEffect(it) }
        }

        override fun event(event: OAuth.Event) = Unit
        override fun initState(state: OAuth.State) { this.state.value = state }
    }
}
