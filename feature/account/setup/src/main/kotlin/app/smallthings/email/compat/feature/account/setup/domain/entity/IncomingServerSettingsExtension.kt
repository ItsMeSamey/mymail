package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType

internal fun IncomingServerSettings.toIncomingProtocolType(): IncomingProtocolType {
    when (this) {
        is ImapServerSettings -> return IncomingProtocolType.IMAP
        else -> throw IllegalArgumentException("Unsupported incoming server settings type: $this")
    }
}
