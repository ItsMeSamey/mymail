package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.domain.normalizedServerUsername
import app.smallthings.email.compat.feature.account.common.domain.entity.serverProtocol
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative

internal class IncomingServerSettingsValidator : IncomingServerSettingsContract.Validator {
    override fun validate(state: IncomingServerSettingsContract.State) = ServerFormNative.validate(
        protocol = state.protocolType.serverProtocol,
        authentication = state.authenticationType,
        server = state.server.value,
        port = state.port.value,
        username = state.username.value.normalizedServerUsername(state.originalUsername),
        password = state.password.value,
        prefix = state.imapPrefix.value,
        originalPrefix = state.originalManualImapPrefix,
    )
}
