package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.RemoteFolder

enum class IncomingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    IMAP(Protocols.IMAP, ConnectionSecurity.SSL_TLS_REQUIRED),
    POP3(Protocols.POP3, ConnectionSecurity.SSL_TLS_REQUIRED),
    ;

    companion object {
        val DEFAULT = IMAP

        fun all(): List<IncomingProtocolType> = entries

        fun fromName(name: String): IncomingProtocolType {
            return fromNameOrNull(name) ?: throw IllegalArgumentException("Unknown protocol: $name")
        }

        fun fromNameOrNull(name: String): IncomingProtocolType? {
            return entries.find { it.defaultName == name }
        }
    }
}

internal val IncomingProtocolType.serverProtocol: ServerProtocol
    get() = when (this) {
        IncomingProtocolType.IMAP -> ServerProtocol.Imap
        IncomingProtocolType.POP3 -> ServerProtocol.Pop3
    }

fun IncomingProtocolType.toDefaultPort(security: ConnectionSecurity): Long = serverProtocol.defaultPort(security)

data class AccountDisplayOptions(
    val accountName: String,
    val displayName: String,
    val emailSignature: String?,
)

data class AccountOptions(
    val accountName: String,
    val displayName: String,
    val emailSignature: String?,
    val checkFrequencyInMinutes: Int,
    val showNotification: Boolean,
)

data class AccountState(
    val id: AccountId? = null,
    val emailAddress: String? = null,
    val incomingServerSettings: ServerSettings? = null,
    val outgoingServerSettings: ServerSettings? = null,
    val authorizationState: AuthorizationState? = null,
    val specialFolderSettings: SpecialFolderSettings? = null,
    val displayOptions: AccountDisplayOptions? = null,
    val syncOptions: AccountSyncOptions? = null,
    // Persisted privacy returned by the loader; validation refreshes it for every transport probe.
    val isHideUserAgent: Boolean = false,
)

data class AuthorizationState(
    val value: String? = null,
)

/**
 * Enum representing the mode a user is interacting with an account or setting.
 */
enum class InteractionMode {
    Create,
    Edit,
}

sealed interface SpecialFolderOption {
    data class None(
        val isAutomatic: Boolean = false,
    ) : SpecialFolderOption

    data class Regular(
        val remoteFolder: RemoteFolder,
    ) : SpecialFolderOption

    data class Special(
        val isAutomatic: Boolean = false,
        val remoteFolder: RemoteFolder,
    ) : SpecialFolderOption
}

data class SpecialFolderOptions(
    val automaticSelectionComplete: Boolean,
    val archiveSpecialFolderOptions: List<SpecialFolderOption>,
    val draftsSpecialFolderOptions: List<SpecialFolderOption>,
    val sentSpecialFolderOptions: List<SpecialFolderOption>,
    val spamSpecialFolderOptions: List<SpecialFolderOption>,
    val trashSpecialFolderOptions: List<SpecialFolderOption>,
)

data class SpecialFolderSettings(
    val archiveSpecialFolderOption: SpecialFolderOption,
    val draftsSpecialFolderOption: SpecialFolderOption,
    val sentSpecialFolderOption: SpecialFolderOption,
    val spamSpecialFolderOption: SpecialFolderOption,
    val trashSpecialFolderOption: SpecialFolderOption,
)
