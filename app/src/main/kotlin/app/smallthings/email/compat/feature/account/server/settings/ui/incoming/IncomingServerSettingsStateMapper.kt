package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.domain.normalizedServerUsername
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.toAuthType
import app.smallthings.email.compat.feature.account.common.domain.entity.toAuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.toConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.toMailConnectionSecurity
import app.smallthings.email.compat.feature.account.server.settings.ui.common.toInvalidEmailDomain
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isSendClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isUseCompression
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField

fun AccountState.toIncomingServerSettingsState() = incomingServerSettings
    ?.toIncomingServerSettingsStateOrNull(isPersisted = id != null)
    ?: State(
        username = StringInputField(value = emailAddress ?: ""),
        server = StringInputField(value = emailAddress?.toInvalidEmailDomain() ?: ""),
    )

// Server settings with an unsupported protocol (e.g. "demo" from the debug/daily DemoAutoDiscovery) are treated
// like missing settings, so the user ends up with the manual configuration defaults instead of a crash.
private fun ServerSettings.toIncomingServerSettingsStateOrNull(isPersisted: Boolean): State? {
    val protocolType = IncomingProtocolType.fromNameOrNull(type) ?: return null
    return State(
        protocolType = protocolType,
        server = StringInputField(value = host),
        security = connectionSecurity.toConnectionSecurity(),
        port = NumberInputField(value = port.toLong()),
        authenticationType = authenticationType.toAuthenticationType(),
        username = StringInputField(value = username),
        password = StringInputField(value = password ?: ""),
        originalUsername = username.takeIf { isPersisted && it != it.trim() },
        originalManualImapPrefix = pathPrefix?.takeIf {
            isPersisted && protocolType == IncomingProtocolType.IMAP &&
                !autoDetectNamespace && it != it.trim()
        },
        clientCertificateAlias = clientCertificateAlias,
        imapAutodetectNamespaceEnabled = autoDetectNamespace,
        imapPrefix = StringInputField(value = pathPrefix ?: ""),
        preserveAbsentImapPrefix = protocolType == IncomingProtocolType.IMAP &&
            !autoDetectNamespace && pathPrefix == null,
        imapUseCompression = isUseCompression,
        imapSendClientInfo = isSendClientInfo,
        imapClientIdPresetKey = normalizeIncomingClientIdPresetKey(clientIdPresetKey),
        imapClientIdCustomName = StringInputField(value = clientIdCustomName ?: ""),
        imapClientIdCustomVersion = StringInputField(value = clientIdCustomVersion ?: ""),
        imapClientIdOauthClientId = StringInputField(value = clientIdOauthClientId ?: ""),
        imapClientIdOauthRedirectUri = StringInputField(value = clientIdOauthRedirectUri ?: ""),
    )
}

internal fun State.toServerSettings(): ServerSettings {
    return ServerSettings(
        type = protocolType.defaultName,
        host = server.value.trim(),
        port = checkNotNull(port.value) { "Missing port" }.toInt(),
        connectionSecurity = security.toMailConnectionSecurity(),
        authenticationType = authenticationType.toAuthType(),
        username = username.value.normalizedServerUsername(originalUsername),
        password = if (authenticationType.isPasswordRequired) password.value else null,
        clientCertificateAlias = clientCertificateAlias,
        extra = createExtras(),
    )
}

private fun State.createExtras(): Map<String, String?> {
    val protocolExtras = if (protocolType == IncomingProtocolType.IMAP) {
        val keepNullPrefix = imapAutodetectNamespaceEnabled || (preserveAbsentImapPrefix && imapPrefix.value.isEmpty())
        val manualPrefix = originalManualImapPrefix?.takeIf { it == imapPrefix.value } ?: imapPrefix.value.trim()
        ImapStoreSettings.createExtra(
            autoDetectNamespace = imapAutodetectNamespaceEnabled,
            pathPrefix = if (keepNullPrefix) null else manualPrefix,
            useCompression = imapUseCompression,
            sendClientInfo = imapSendClientInfo,
        )
    } else {
        emptyMap()
    }
    val identityExtras = buildMap<String, String?> {
        put(ImapStoreSettings.CLIENT_ID_PRESET_KEY, normalizeIncomingClientIdPresetKey(imapClientIdPresetKey))
        imapClientIdCustomName.value.trim().takeIf { it.isNotEmpty() }
            ?.let { put(ImapStoreSettings.CLIENT_ID_CUSTOM_NAME, it) }
        imapClientIdCustomVersion.value.trim().takeIf { it.isNotEmpty() }
            ?.let { put(ImapStoreSettings.CLIENT_ID_CUSTOM_VERSION, it) }
        imapClientIdOauthClientId.value.trim().takeIf { it.isNotEmpty() }
            ?.let { put(ImapStoreSettings.CLIENT_ID_OAUTH_CLIENT_ID, it) }
        imapClientIdOauthRedirectUri.value.trim().takeIf { it.isNotEmpty() }
            ?.let { put(ImapStoreSettings.CLIENT_ID_OAUTH_REDIRECT_URI, it) }
    }
    return protocolExtras + identityExtras
}
