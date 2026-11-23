package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerSettingsDomainContract.UseCase
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidateImapPrefix
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidatePassword
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidatePort
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidateServer
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidateUsername
import app.smallthings.email.core.validation.ValidationOutcome

internal class IncomingServerSettingsValidator(
    private val serverValidator: UseCase.ValidateServer = ValidateServer(),
    private val portValidator: UseCase.ValidatePort = ValidatePort(),
    private val usernameValidator: UseCase.ValidateUsername = ValidateUsername(),
    private val passwordValidator: UseCase.ValidatePassword = ValidatePassword(),
    private val imapPrefixValidator: UseCase.ValidateImapPrefix = ValidateImapPrefix(),
) : IncomingServerSettingsContract.Validator {
    override fun validateServer(server: String): ValidationOutcome {
        return serverValidator.execute(server)
    }

    override fun validatePort(port: Long?): ValidationOutcome {
        return portValidator.execute(port)
    }

    override fun validateUsername(username: String): ValidationOutcome {
        return usernameValidator.execute(username)
    }

    override fun validatePassword(password: String): ValidationOutcome {
        return passwordValidator.execute(password)
    }

    override fun validateImapPrefix(imapPrefix: String): ValidationOutcome {
        return imapPrefixValidator.execute(imapPrefix)
    }
}
