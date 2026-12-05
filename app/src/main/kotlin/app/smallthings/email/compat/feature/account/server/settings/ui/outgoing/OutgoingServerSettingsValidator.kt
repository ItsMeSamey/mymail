package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.domain.normalizedServerUsername
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol

internal class OutgoingServerSettingsValidator : OutgoingServerSettingsContract.Validator {
    override fun validate(state: OutgoingServerSettingsContract.State) = ServerFormNative.validate(
        protocol = ServerProtocol.Smtp,
        authentication = state.authenticationType,
        server = state.server.value,
        port = state.port.value,
        username = state.username.value.normalizedServerUsername(state.originalUsername),
        password = state.password.value,
    )
}
