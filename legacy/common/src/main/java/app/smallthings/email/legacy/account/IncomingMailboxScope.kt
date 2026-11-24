package app.smallthings.email.legacy.account

import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix

/** Captures the settings that select the mailbox for later comparison. */
fun ServerSettings.captureIncomingMailboxScope(): (ServerSettings) -> Boolean {
    val original = mailboxScope()
    return { candidate -> candidate.mailboxScope() == original }
}

private data class IncomingMailboxScope(
    val protocol: String,
    val host: String,
    val port: Int,
    val username: String,
    val autoDetectNamespace: Boolean?,
    val manualNamespacePrefix: String?,
    val usesImplicitCertificateIdentity: Boolean,
    val implicitCertificateAlias: String?,
)

private fun ServerSettings.mailboxScope(): IncomingMailboxScope {
    val namespaceMode = if (type == Protocols.IMAP) autoDetectNamespace else null
    // With no explicit authorization identity, SASL EXTERNAL lets the certificate select the mailbox.
    val usesImplicitCertificateIdentity = authenticationType == AuthType.EXTERNAL && username.isBlank()
    return IncomingMailboxScope(
        protocol = type,
        host = buildString(host.length) {
            for (character in host) {
                append(if (character in 'A'..'Z') character.lowercaseChar() else character)
            }
        },
        port = port,
        username = username,
        autoDetectNamespace = namespaceMode,
        manualNamespacePrefix = if (namespaceMode == false) pathPrefix else null,
        usesImplicitCertificateIdentity = usesImplicitCertificateIdentity,
        implicitCertificateAlias = if (usesImplicitCertificateIdentity) clientCertificateAlias else null,
    )
}
