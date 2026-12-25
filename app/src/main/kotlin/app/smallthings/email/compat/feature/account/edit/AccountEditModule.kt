package app.smallthings.email.compat.feature.account.edit

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.featureAccountCommonModule
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.compat.feature.account.edit.domain.usecase.GetAccountState
import app.smallthings.email.compat.feature.account.edit.domain.usecase.LoadAccountState
import app.smallthings.email.compat.feature.account.edit.domain.usecase.SaveServerSettings
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify.ModifyOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.oauth.featureAccountOAuthModule
import app.smallthings.email.compat.feature.account.server.certificate.featureAccountServerCertificateModule
import app.smallthings.email.compat.feature.account.server.settings.featureAccountServerSettingsModule
import app.smallthings.email.compat.feature.account.server.validation.featureAccountServerValidationModule
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.ServerSettings
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureAccountEditModule = module {
    includes(
        featureAccountCommonModule,
        featureAccountOAuthModule,
        featureAccountServerCertificateModule,
        featureAccountServerSettingsModule,
        featureAccountServerValidationModule,
    )

    factory<AccountEditDomainContract.UseCase.LoadAccountState> {
        LoadAccountState(
            accountStateLoader = get(),
            accountStateRepository = get(),
        )
    }

    factory<AccountEditDomainContract.UseCase.GetAccountState> {
        GetAccountState(
            accountStateRepository = get(),
        )
    }

    factory<AccountEditDomainContract.UseCase.SaveServerSettings> {
        SaveServerSettings(
            getAccountState = get(),
            serverSettingsUpdater = get(),
        )
    }

    viewModel { (accountUuid: String) ->
        ModifyIncomingServerSettingsViewModel(
            accountId = AccountIdFactory.of(accountUuid),
            accountStateLoader = get(),
            accountStateRepository = get(),
        )
    }

    viewModel { (accountUuid: String) ->
        ModifyOutgoingServerSettingsViewModel(
            accountId = AccountIdFactory.of(accountUuid),
            accountStateLoader = get(),
            accountStateRepository = get(),
        )
    }

    viewModel { (accountUuid: String) ->
        SaveIncomingServerSettingsViewModel(
            accountId = AccountIdFactory.of(accountUuid),
            saveServerSettings = get(),
        )
    }

    viewModel { (accountUuid: String) ->
        SaveOutgoingServerSettingsViewModel(
            accountId = AccountIdFactory.of(accountUuid),
            saveServerSettings = get(),
        )
    }
}

interface AccountEditExternalContract {

    sealed interface AccountUpdaterResult {
        data class Success(val accountId: AccountId) : AccountUpdaterResult
        data class Failure(val error: AccountUpdaterFailure) : AccountUpdaterResult
    }

    sealed interface AccountUpdaterFailure {
        data object MailboxChangeRequiresNewAccount : AccountUpdaterFailure
        data class AccountNotFound(val accountId: AccountId) : AccountUpdaterFailure
        data class UnknownError(val error: Exception) : AccountUpdaterFailure
    }

    fun interface AccountServerSettingsUpdater {
        /** A read-only check for the existing account edit flow, before opening a connection. */
        suspend fun checkIncomingMailboxScope(
            accountId: AccountId, serverSettings: ServerSettings,
        ): AccountUpdaterFailure? =
            AccountUpdaterFailure.UnknownError(IllegalStateException("Incoming mailbox check unavailable"))

        suspend fun updateServerSettings(
            accountId: AccountId,
            isIncoming: Boolean,
            serverSettings: ServerSettings,
            authorizationState: AuthorizationState?,
        ): AccountUpdaterResult
    }
}
