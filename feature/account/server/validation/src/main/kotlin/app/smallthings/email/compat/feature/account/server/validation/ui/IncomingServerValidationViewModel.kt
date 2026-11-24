package app.smallthings.email.compat.feature.account.server.validation.ui

import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract.UseCase

class IncomingServerValidationViewModel(
    accountStateRepository: AccountDomainContract.AccountStateRepository,
    accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
    validateServerSettings: UseCase.ValidateServerSettings,
    authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
    certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    oAuthViewModel: AccountOAuthContract.ViewModel,
    initialState: ServerValidationContract.State? = null,
    checkedIncomingEdit: AccountState? = null,
) : BaseServerValidationViewModel(
    accountStateRepository = accountStateRepository,
    accountStateLoader = accountStateLoader,
    validateServerSettings = validateServerSettings,
    authorizationStateRepository = authorizationStateRepository,
    certificateErrorRepository = certificateErrorRepository,
    oAuthViewModel = oAuthViewModel,
    initialState = initialState,
    isIncomingValidation = true,
    checkedIncomingEdit = checkedIncomingEdit,
),
    ServerValidationContract.IncomingViewModel
