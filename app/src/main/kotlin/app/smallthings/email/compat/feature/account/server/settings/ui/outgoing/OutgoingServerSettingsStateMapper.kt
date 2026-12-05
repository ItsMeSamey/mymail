package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.domain.normalizedServerUsername
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.OutgoingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.toAuthType
import app.smallthings.email.compat.feature.account.common.domain.entity.toAuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.toConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.toMailConnectionSecurity
import app.smallthings.email.compat.feature.account.server.settings.ui.common.toInvalidEmailDomain
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField

fun AccountState.toOutgoingServerSettingsState(): State {
    // Server settings with an unsupported protocol (e.g. "demo" from the debug/daily DemoAutoDiscovery) are treated
    // like missing settings, so the user ends up with the manual configuration defaults.
    val outgoingSettings = outgoingServerSettings?.takeIf { OutgoingProtocolType.fromNameOrNull(it.type) != null }
    val password = getOutgoingServerPassword(outgoingSettings)

    val supportsOAuth2 = incomingServerSettings?.type != Protocols.POP3
    val state = outgoingSettings?.toOutgoingServerSettingsState(password, isPersisted = id != null)
        ?: State(
            username = StringInputField(value = emailAddress ?: ""),
            password = StringInputField(value = password),
            server = StringInputField(value = emailAddress?.toInvalidEmailDomain() ?: ""),
        )
    return state.copy(supportsOAuth2 = supportsOAuth2)
}

private fun AccountState.getOutgoingServerPassword(outgoingSettings: ServerSettings?): String {
    return if (outgoingSettings?.authenticationType?.toAuthenticationType()?.isPasswordRequired == false) {
        ""
    } else {
        outgoingSettings?.password ?: incomingServerSettings?.password ?: ""
    }
}

private fun ServerSettings.toOutgoingServerSettingsState(password: String, isPersisted: Boolean): State {
    return State(
        server = StringInputField(value = host),
        security = connectionSecurity.toConnectionSecurity(),
        port = NumberInputField(value = port.toLong()),
        authenticationType = authenticationType.toAuthenticationType(),
        username = StringInputField(value = username),
        originalUsername = username.takeIf { isPersisted && it != it.trim() },
        password = StringInputField(value = password),
        clientCertificateAlias = clientCertificateAlias,
    )
}

internal fun State.toServerSettings(): ServerSettings {
    val normalizedUsername = username.value.normalizedServerUsername(originalUsername)
    return ServerSettings(
        type = "smtp",
        host = server.value.trim(),
        port = checkNotNull(port.value) { "Missing port" }.toInt(),
        connectionSecurity = security.toMailConnectionSecurity(),
        authenticationType = authenticationType.toAuthType(),
        username = if (authenticationType.isUsernameRequired) normalizedUsername else "",
        password = if (authenticationType.isPasswordRequired) password.value else null,
        clientCertificateAlias = clientCertificateAlias,
    )
}
