package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import android.content.Context
import android.text.InputType
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.settings.ui.common.NativeServerForm
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerEditorRole
import app.smallthings.email.compat.feature.account.server.settings.ui.common.mapper.toResourceString
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Effect
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.smallthingz.ui.MailServerFormPresentation

fun OutgoingServerSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: OutgoingServerSettingsContract.ViewModel,
): View {
    val resources = context.resources
    val form = NativeServerForm(context, context.getString(R.string.account_server_settings_outgoing_top_bar_title),
        lifecycleOwner, { viewModel.event(Event.OnBackClicked) }, { viewModel.event(Event.OnNextClicked) })
    form.retainEditorFocus("outgoing")
    val server = form.field(ServerEditorRole.Server, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { viewModel.event(Event.ServerChanged(it)) }
    val port = form.field(ServerEditorRole.Port, InputType.TYPE_CLASS_NUMBER) {
        viewModel.event(Event.PortChanged(it.toLongOrNull()))
    }
    val security = form.selector(R.string.account_server_settings_security_label,
        { ConnectionSecurity.all() }, { it.toResourceString(resources) }, { viewModel.state.value.security }, { viewModel.event(Event.SecurityChanged(it)) })
    val authentication = form.selector(R.string.account_server_settings_authentication_label,
        { viewModel.state.value.availableAuthenticationTypes }, { it.toResourceString(resources) },
        { viewModel.state.value.authenticationType },
        { viewModel.event(Event.AuthenticationTypeChanged(it)) })
    val username = form.field(ServerEditorRole.Username, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) { viewModel.event(Event.UsernameChanged(it)) }
    username.editor.setAutofillHints(View.AUTOFILL_HINT_USERNAME, View.AUTOFILL_HINT_EMAIL_ADDRESS)
    val password = form.password(viewModel.mode) { viewModel.event(Event.PasswordChanged(it)) }
    val certificate = form.certificate({ viewModel.state.value.clientCertificateAlias }) {
        viewModel.event(Event.ClientCertificateChanged(it))
    }
    var loaded = false
    form.collect {
        launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.collectEffects { effect ->
                when (effect) { Effect.NavigateNext -> onNext(); Effect.NavigateBack -> onBack() }
            }
        }
        if (!form.isAttachedToWindow) return@collect
        launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.state.collect { state -> form.bind {
                form.showLoadState(state.loadState) { viewModel.event(Event.RetryLoadAccountState) }
                val rows = MailServerFormPresentation.outgoing(
                    usernameRequired = state.authenticationType.isUsernameRequired,
                    passwordRequired = state.authenticationType.isPasswordRequired,
                    secure = state.security != ConnectionSecurity.None,
                    certificateAuth = state.authenticationType == AuthenticationType.ClientCertificate,
                )
                server.bind(state.server.value, state.server.error?.toResourceString(resources))
                security.bind()
                port.bind(state.port.value?.toString().orEmpty(), state.port.error?.toResourceString(resources))
                authentication.bind()
                username.bind(state.username.value, state.username.error?.toResourceString(resources), rows.username)
                password.bind(state.password.value, state.password.error?.toResourceString(resources), rows.password)
                certificate.bind(state.clientCertificateAlias ?: context.getString(R.string.account_server_settings_client_certificate_none_selected),
                    visible = rows.certificate)
            } }
        }
        if (!loaded) { loaded = true; viewModel.event(Event.LoadAccountState) }
    }
    return form
}
