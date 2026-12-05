package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import android.content.Context
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import android.text.InputType
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.settings.ui.common.NativeServerForm
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerEditorRole
import app.smallthings.email.compat.feature.account.server.settings.ui.common.mapper.toResourceString
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Effect
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.smallthingz.ui.MailServerFormPresentation

fun IncomingServerSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: (IncomingServerSettingsContract.State) -> Unit,
    onBack: () -> Unit,
    viewModel: IncomingServerSettingsContract.ViewModel,
    onConnectionInvalid: (() -> Unit)? = null,
): View {
    val title = if (onConnectionInvalid == null) R.string.account_server_settings_incoming_top_bar_title
        else R.string.account_server_settings_client_identity_title
    val form = NativeServerForm(context, context.getString(title), lifecycleOwner, { viewModel.event(Event.OnBackClicked) }) {
        viewModel.event(Event.OnNextClicked)
        val state = viewModel.state.value
        if (state.server.error != null || state.port.error != null || state.username.error != null ||
            state.password.error != null || state.imapPrefix.error != null
        ) onConnectionInvalid?.invoke()
    }
    form.retainEditorFocus(if (onConnectionInvalid == null) "incoming" else "client-identity")
    val bindConnection = if (onConnectionInvalid == null) form.connectionFields(context, viewModel) else null
    val clientInfo = form.toggle(R.string.account_server_settings_incoming_imap_send_client_info_label) {
        viewModel.event(Event.ImapSendClientInfoChanged(it))
    }
    val profile = form.selector(
        R.string.account_server_settings_client_profile,
        { offeredClientProfiles(viewModel.state.value.server.value) },
        { clientProfileLabel(context, it) },
        { normalizeIncomingClientIdPresetKey(viewModel.state.value.imapClientIdPresetKey) },
    ) { viewModel.event(Event.ImapClientIdPresetChanged(it)) }
    val clientName = form.field(ServerEditorRole.ClientName) {
        viewModel.event(Event.ImapClientIdCustomNameChanged(it))
    }
    val clientVersion = form.field(ServerEditorRole.ClientVersion) {
        viewModel.event(Event.ImapClientIdCustomVersionChanged(it))
    }
    val oauthClient = form.field(ServerEditorRole.OAuthClientId) {
        viewModel.event(Event.ImapClientIdOauthClientIdChanged(it))
    }
    val oauthRedirect = form.field(ServerEditorRole.OAuthRedirectUri,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) {
        viewModel.event(Event.ImapClientIdOauthRedirectUriChanged(it))
    }
    var boundProfile: String? = null
    var desktopOffered = false
    var profileVisible: Boolean? = null
    var loaded = false
    form.collect(joinIdentityRows = onConnectionInvalid != null) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.collectEffects { effect ->
                when (effect) { Effect.NavigateNext -> onNext(viewModel.state.value); Effect.NavigateBack -> onBack() }
            }
        }
        if (!form.isAttachedToWindow) return@collect
        launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.state.collect { state -> form.bind {
                form.showLoadState(state.loadState) { viewModel.event(Event.RetryLoadAccountState) }
                val rows = MailServerFormPresentation.incoming(
                    connection = bindConnection != null,
                    creating = viewModel.mode == InteractionMode.Create,
                    imap = state.protocolType == IncomingProtocolType.IMAP,
                    autoNamespace = state.imapAutodetectNamespaceEnabled,
                    sendClientInfo = state.imapSendClientInfo,
                    customProfile = state.imapClientIdPresetKey == ClientIdPresets.CUSTOM_KEY,
                    oauth = state.authenticationType == AuthenticationType.OAuth2,
                    passwordRequired = state.authenticationType.isPasswordRequired,
                    secure = state.security != ConnectionSecurity.None,
                    certificateAuth = state.authenticationType == AuthenticationType.ClientCertificate,
                )
                bindConnection?.invoke(state, rows)
                clientInfo.visibility = if (rows.sendClientInfo) View.VISIBLE else View.GONE
                clientInfo.isChecked = state.imapSendClientInfo
                val offersDesktop = ClientIdPresets.EMAIL_DESKTOP.key in offeredClientProfiles(state.server.value)
                if (boundProfile != state.imapClientIdPresetKey || desktopOffered != offersDesktop ||
                    profileVisible != rows.clientProfile
                ) {
                    boundProfile = state.imapClientIdPresetKey
                    desktopOffered = offersDesktop
                    profileVisible = rows.clientProfile
                    profile.bind(visible = rows.clientProfile)
                }
                clientName.bind(state.imapClientIdCustomName.value, visible = rows.customNameAndVersion)
                clientVersion.bind(state.imapClientIdCustomVersion.value, visible = rows.customNameAndVersion)
                oauthClient.bind(state.imapClientIdOauthClientId.value, visible = rows.customOAuthFields)
                oauthRedirect.bind(state.imapClientIdOauthRedirectUri.value, visible = rows.customOAuthFields)
            } }
        }
        if (!loaded) { loaded = true; viewModel.event(Event.LoadAccountState) }
    }
    return form
}

private fun NativeServerForm.connectionFields(
    context: Context,
    viewModel: IncomingServerSettingsContract.ViewModel,
): (IncomingServerSettingsContract.State, MailServerFormPresentation.Rows) -> Unit {
    val resources = context.resources
    val protocol = selector(R.string.account_server_settings_protocol_type_label,
        { IncomingProtocolType.all() }, { it.toString() }, { viewModel.state.value.protocolType }, { viewModel.event(Event.ProtocolTypeChanged(it)) })
    val hint = text(context.getString(R.string.account_server_settings_pop3_hint_title) + "\n" +
        context.getString(R.string.account_server_settings_pop3_hint_text))
    val server = field(ServerEditorRole.Server, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { viewModel.event(Event.ServerChanged(it)) }
    val port = field(ServerEditorRole.Port, InputType.TYPE_CLASS_NUMBER) {
        viewModel.event(Event.PortChanged(it.toLongOrNull()))
    }
    val security = selector(R.string.account_server_settings_security_label,
        { ConnectionSecurity.all() }, { it.toResourceString(resources) }, { viewModel.state.value.security }, { viewModel.event(Event.SecurityChanged(it)) })
    val authentication = selector(R.string.account_server_settings_authentication_label,
        { viewModel.state.value.allowedAuthenticationTypes }, { it.toResourceString(resources) },
        { viewModel.state.value.authenticationType },
        { viewModel.event(Event.AuthenticationTypeChanged(it)) })
    val username = field(ServerEditorRole.Username, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) { viewModel.event(Event.UsernameChanged(it)) }
    username.editor.setAutofillHints(View.AUTOFILL_HINT_USERNAME, View.AUTOFILL_HINT_EMAIL_ADDRESS)
    val password = password(viewModel.mode) { viewModel.event(Event.PasswordChanged(it)) }
    val certificate = certificate({ viewModel.state.value.clientCertificateAlias }) {
        viewModel.event(Event.ClientCertificateChanged(it))
    }
    val autoNamespace = toggle(R.string.account_server_settings_incoming_imap_namespace_label) {
        viewModel.event(Event.ImapAutoDetectNamespaceChanged(it))
    }
    val prefix = field(ServerEditorRole.ImapPrefix) { viewModel.event(Event.ImapPrefixChanged(it)) }
    val compression = toggle(R.string.account_server_settings_incoming_imap_compression_label) {
        viewModel.event(Event.ImapUseCompressionChanged(it))
    }
    return { state, rows ->
        protocol.bind(visible = rows.protocol)
        hint.visibility = if (rows.pop3Hint) View.VISIBLE else View.GONE
        server.bind(state.server.value, state.server.error?.toResourceString(resources))
        security.bind()
        port.bind(state.port.value?.toString().orEmpty(), state.port.error?.toResourceString(resources))
        authentication.bind()
        username.bind(state.username.value, state.username.error?.toResourceString(resources))
        password.bind(state.password.value, state.password.error?.toResourceString(resources), rows.password)
        certificate.bind(state.clientCertificateAlias ?: context.getString(R.string.account_server_settings_client_certificate_none_selected),
                    visible = rows.certificate)
        autoNamespace.visibility = if (rows.namespaceAndCompression) View.VISIBLE else View.GONE
        autoNamespace.isChecked = state.imapAutodetectNamespaceEnabled
        prefix.bind(if (state.imapAutodetectNamespaceEnabled) "" else state.imapPrefix.value,
            state.imapPrefix.error?.toResourceString(resources), rows.imapPrefix)
        compression.visibility = if (rows.namespaceAndCompression) View.VISIBLE else View.GONE
        compression.isChecked = state.imapUseCompression
    }
}


internal fun offeredClientProfiles(server: String): List<String> {
    val host = server.trim().lowercase()
    return buildList {
        add(ClientIdPresets.EMAIL_MOBILE.key)
        // AOL's desktop registration requires a loopback callback.
        if (host != "aol.com" && !host.endsWith(".aol.com")) add(ClientIdPresets.EMAIL_DESKTOP.key)
        add(ClientIdPresets.CUSTOM_KEY)
    }
}

internal fun clientProfileLabel(context: Context, key: String): String = when (key) {
    ClientIdPresets.EMAIL_MOBILE.key -> context.getString(R.string.account_server_settings_client_mobile)
    ClientIdPresets.EMAIL_DESKTOP.key -> context.getString(R.string.account_server_settings_client_desktop)
    ClientIdPresets.CUSTOM_KEY -> context.getString(R.string.account_server_settings_client_custom)
    else -> context.getString(R.string.account_settings_client_identity_unknown)
}
