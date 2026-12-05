package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.domain.normalizedServerUsername
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol

internal class IncomingServerSettingsValidator : IncomingServerSettingsContract.Validator {
    override fun validate(state: IncomingServerSettingsContract.State) = ServerFormNative.validate(
        protocol = when (state.protocolType) {
            IncomingProtocolType.IMAP -> ServerProtocol.Imap
            IncomingProtocolType.POP3 -> ServerProtocol.Pop3
        },
        authentication = state.authenticationType,
        server = state.server.value,
        port = state.port.value,
        username = state.username.value.normalizedServerUsername(state.originalUsername),
        password = state.password.value,
        prefix = state.imapPrefix.value,
        originalPrefix = state.originalManualImapPrefix,
    )
}
