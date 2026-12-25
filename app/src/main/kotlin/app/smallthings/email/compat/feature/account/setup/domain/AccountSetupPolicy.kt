package app.smallthings.email.compat.feature.account.setup.domain

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.ServerOperation
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.core.common.oauth.OAuthConfigurationProvider
import app.smallthings.email.core.validation.ValidationOutcome

// Entries and actions are in the wire order of the mail_account_setup_policy_v1 table.
internal enum class SetupEvent {
    Start, DiscoveryResult, IncomingEdited, IncomingValidated, OutgoingEdited, OutgoingValidated,
    FoldersDetected, FoldersEdited, DisplayAccepted, SyncAccepted, AccountCreated, DiscoveryBack, ScreenBack,
}

internal enum class ProviderPlan { Unusable, Preserve, StripIncomingOAuth, StripOutgoingOAuth, StripBothOAuth }

@JvmInline
internal value class SetupAction(val wire: Int) {
    val destination get() = wire and 15
    val anchor get() = wire ushr 4

    companion object {
        const val FINISH = 10
        const val EXIT = 11
        const val BACK = 12
    }
}

internal object AccountSetupPolicy {
    init { MailNativeLibrary.load() }
    @JvmStatic private external fun loadV1(): ByteArray
    private const val PASSWORD = 1
    private const val OAUTH = 2
    private const val REGISTERED = 4
    private val eventCount = SetupEvent.entries.size
    private val routesSize = 4 * eventCount
    private val table = loadV1().also { check(it.size == routesSize + 64) }

    fun action(event: SetupEvent, automatic: Boolean, specialFolders: Boolean): SetupAction {
        val mode = (if (automatic) 1 else 0) + (if (specialFolders) 2 else 0)
        return SetupAction(table[mode * eventCount + event.ordinal].toInt() and 0xff)
    }

    fun providerPlan(
        incoming: List<AuthenticationType>, incomingHost: String,
        outgoing: List<AuthenticationType>, outgoingHost: String,
        registrations: OAuthConfigurationProvider,
    ): ProviderPlan {
        val incomingFacts = authenticationFacts(incoming, incomingHost, registrations)
        val outgoingFacts = authenticationFacts(outgoing, outgoingHost, registrations)
        return ProviderPlan.entries[table[routesSize + incomingFacts * 8 + outgoingFacts].toInt()]
    }

    private fun authenticationFacts(
        methods: List<AuthenticationType>, host: String, registrations: OAuthConfigurationProvider,
    ): Int {
        var facts = 0
        for (method in methods) {
            facts = facts or when (method) {
                AuthenticationType.OAuth2 -> OAUTH
                AuthenticationType.PasswordCleartext, AuthenticationType.PasswordEncrypted -> PASSWORD
            }
            if (facts == (PASSWORD or OAUTH)) break
        }
        if (facts and OAUTH != 0 && registrations.getConfiguration(host) != null) facts = facts or REGISTERED
        return facts
    }
}

interface DomainContract {

    interface UseCase {
        fun interface GetAutoDiscovery {
            suspend fun execute(emailAddress: String): AutoDiscoveryResult
        }

        fun interface CreateAccount {
            suspend fun execute(accountState: AccountState): AccountCreatorResult
        }

        fun interface ValidateConfigurationApproval {
            fun execute(isApproved: Boolean?, isAutoDiscoveryTrusted: Boolean?): ValidationOutcome
        }

        fun interface ValidateAccountName {
            fun execute(accountName: String): ValidationOutcome
        }

        fun interface ValidateDisplayName {
            fun execute(displayName: String): ValidationOutcome
        }

        fun interface ValidateEmailSignature {
            fun execute(emailSignature: String): ValidationOutcome
        }

        fun interface GetSpecialFolderOptions {
            suspend fun loadFor(accountState: AccountState, operation: ServerOperation): SpecialFolderOptions
        }
    }
}
