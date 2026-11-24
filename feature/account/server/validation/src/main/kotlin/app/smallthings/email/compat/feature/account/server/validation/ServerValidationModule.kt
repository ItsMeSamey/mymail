package app.smallthings.email.compat.feature.account.server.validation

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.featureAccountCommonModule
import app.smallthings.email.compat.feature.account.oauth.featureAccountOAuthModule
import app.smallthings.email.compat.feature.account.server.certificate.featureAccountServerCertificateModule
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract
import app.smallthings.email.compat.feature.account.server.validation.domain.usecase.ValidateServerSettings
import app.smallthings.email.compat.feature.account.server.validation.ui.IncomingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.OutgoingServerValidationViewModel
import app.smallthings.email.legacy.mail.store.imap.ImapServerSettingsValidator
import app.smallthings.email.legacy.mail.store.pop3.Pop3ServerSettingsValidator
import app.smallthings.email.legacy.mail.transport.smtp.SmtpServerSettingsValidator
import app.smallthings.email.core.common.coreCommonModule
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureAccountServerValidationModule = module {
    includes(
        coreCommonModule,
        featureAccountCommonModule,
        featureAccountServerCertificateModule,
        featureAccountOAuthModule,
    )

    factory<ServerValidationDomainContract.UseCase.ValidateServerSettings> {
        ValidateServerSettings(
            authStateStorage = get(),
            imapValidator = ImapServerSettingsValidator(
                trustedSocketFactory = get(),
                oAuth2TokenProviderFactory = get(),
                clientInfoAppName = get(named("ClientInfoAppName")),
                clientInfoAppVersion = get(named("ClientInfoAppVersion")),
            ),
            pop3Validator = Pop3ServerSettingsValidator(
                trustedSocketFactory = get(),
            ),
            smtpValidator = SmtpServerSettingsValidator(
                trustedSocketFactory = get(),
                oAuth2TokenProviderFactory = get(),
            ),
        )
    }

    viewModel { parameters ->
        IncomingServerValidationViewModel(
            checkedIncomingEdit = parameters.getOrNull<AccountState>(),
            validateServerSettings = get(),
            accountStateRepository = get(),
            accountStateLoader = get(),
            authorizationStateRepository = get(),
            certificateErrorRepository = get(),
            oAuthViewModel = get(),
        )
    }

    viewModel {
        OutgoingServerValidationViewModel(
            validateServerSettings = get(),
            accountStateRepository = get(),
            accountStateLoader = get(),
            authorizationStateRepository = get(),
            certificateErrorRepository = get(),
            oAuthViewModel = get(),
        )
    }
}
