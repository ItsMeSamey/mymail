package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateConfigurationApproval
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.validation.ValidationOutcome

internal class AccountAutoDiscoveryValidator(
    private val configurationApprovalValidator: UseCase.ValidateConfigurationApproval = ValidateConfigurationApproval(),
) : AccountAutoDiscoveryContract.Validator {

    override fun validateEmailAddress(emailAddress: String): ValidationOutcome {
        return MailboxNative.validateAccount(emailAddress)
    }

    override fun validatePassword(password: String): ValidationOutcome {
        return ServerFormNative.validatePassword(password)
    }

    override fun validateConfigurationApproval(
        isApproved: Boolean?,
        isAutoDiscoveryTrusted: Boolean?,
    ): ValidationOutcome {
        return configurationApprovalValidator.execute(isApproved, isAutoDiscoveryTrusted)
    }
}
