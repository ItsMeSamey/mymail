package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal val IncomingServerSettingsContract.State.allowedAuthenticationTypes: ImmutableList<AuthType>
    get() = protocolType.allowedAuthenticationTypes.toImmutableList()

internal val IncomingProtocolType.allowedAuthenticationTypes: List<AuthType>
    get() = when (this) {
        IncomingProtocolType.IMAP -> {
            listOf(
                AuthType.PLAIN,
                AuthType.CRAM_MD5,
                AuthType.EXTERNAL,
                AuthType.XOAUTH2,
            )
        }

        IncomingProtocolType.POP3 -> {
            listOf(
                AuthType.PLAIN,
                AuthType.CRAM_MD5,
                AuthType.EXTERNAL,
            )
        }
    }
