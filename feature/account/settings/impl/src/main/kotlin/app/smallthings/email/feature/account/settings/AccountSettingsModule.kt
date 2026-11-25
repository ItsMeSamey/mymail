package app.smallthings.email.feature.account.settings

import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.impl.DefaultAccountSettingsNavigation
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.domain.usecase.GetAccountName
import app.smallthings.email.feature.account.settings.impl.domain.usecase.GetAccountProfile
import app.smallthings.email.feature.account.settings.impl.domain.usecase.GetLegacyAccount
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateAvatarImage
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateFetchingMailSettings
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateGeneralSettings
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateReadEmailSettings
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateSearchSettings
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateSendingMailSettings
import app.smallthings.email.feature.account.settings.impl.domain.usecase.ValidateAccountName
import app.smallthings.email.feature.account.settings.impl.domain.usecase.ValidateAvatarMonogram
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsOptionsMapper
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsViewModel
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.DefaultAccountAvatarEditor
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsValidator
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsViewModel
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsViewModel
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingBuilder
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingsViewModel
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingContract
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingsOptionsMapper
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingsViewModel
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsViewModel
import org.koin.core.error.InstanceCreationException
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureAccountSettingsModule = module {
    single<AccountSettingsNavigation> { DefaultAccountSettingsNavigation(get()) }
    factory<AccountAvatarEditor> {
        DefaultAccountAvatarEditor(
            accountColors = get<ImmutableList<Int>>(named("AccountColors")),
            monogramCreator = get(),
            validator = get(),
            iconCatalog = get(),
        )
    }

    factory<UseCase.GetAccountName> {
        GetAccountName(
            repository = get(),
        )
    }

    factory<UseCase.UpdateReadMailSettings> {
        UpdateReadEmailSettings(
            repository = get(),
        )
    }

    single {
        val repository = get<LegacyAccountRepository>()
        val scheduler = lazy { get<AccountMailSyncScheduler>() }
        UpdateFetchingMailSettings(
            repository = repository,
            mailSyncScheduler = AccountMailSyncScheduler { account ->
                withContext(Dispatchers.IO) {
                    val resolved = try {
                        scheduler.value
                    } catch (error: InstanceCreationException) {
                        val cause = generateSequence<Throwable>(error) {
                            (it as? InstanceCreationException)?.cause
                        }.last()
                        if (cause is CancellationException) throw cause
                        throw error
                    }
                    // Account removal or a completed sync can race the first scheduler lookup.
                    val latest = repository.observeById(account.id).firstOrNull() ?: return@withContext
                    resolved.reconcile(latest)
                }
            },
        )
    }
    factory<UseCase.UpdateFetchingMailSettings> { get<UpdateFetchingMailSettings>() }
    factory<UseCase.PollingReconciliation> { get<UpdateFetchingMailSettings>() }

    factory<UseCase.UpdateSendingMailSettings> {
        UpdateSendingMailSettings(
            repository = get(),
        )
    }

    factory<UseCase.UpdateSearchSettings> {
        UpdateSearchSettings(
            repository = get(),
        )
    }

    factory<UseCase.GetAccountProfile> {
        GetAccountProfile(
            repository = get(),
        )
    }

    factory<UseCase.GetLegacyAccount> {
        GetLegacyAccount(
            repository = get(),
        )
    }

    factory<UseCase.UpdateAvatarImage> {
        UpdateAvatarImage(
            repository = get(),
            mimeTypeResolver = get(),
            profileRepository = get(),
        )
    }

    factory<UseCase.UpdateGeneralSettings> {
        UpdateGeneralSettings(
            repository = get(),
            avatarImageRepository = get(),
        )
    }

    factory<GeneralSettingsContract.Validator> {
        GeneralSettingsValidator(
            accountNameValidator = ValidateAccountName(),
            avatarMonogramValidator = ValidateAvatarMonogram(),
        )
    }

    factory<GeneralSettingsContract.SettingsBuilder> {
        GeneralSettingsBuilder(
            resources = get<StringsResourceManager>(),
            accountColors = get<ImmutableList<Int>>(named("AccountColors")),
            monogramCreator = get(),
            validator = get(),
            iconCatalog = get(),
        )
    }

    viewModel { params ->
        GeneralSettingsViewModel(
            accountId = params.get(),
            getAccountName = get(),
            getAccountProfile = get(),
            updateGeneralSettings = get(),
            updateAvatarImage = get(),
            logger = get(),
        )
    }

    factory<ReadingMailSettingsContract.SettingsBuilder> {
        ReadingMailSettingsBuilder(
            resources = get<StringsResourceManager>(),
        )
    }

    factory<FetchingMailSettingsOptionsMapper> {
        FetchingMailSettingsOptionsMapper(
            resources = get<StringsResourceManager>(),
        )
    }

    factory<SendingMailSettingsOptionsMapper> {
        SendingMailSettingsOptionsMapper(
            resources = get<StringsResourceManager>(),
        )
    }

    factory<SendingMailSettingContract.SettingsBuilder> {
        SendingMailSettingsBuilder(
            resources = get<StringsResourceManager>(),
            optionMapper = get<SendingMailSettingsOptionsMapper>(),
        )
    }

    factory<FetchingMailSettingsContract.SettingsBuilder> {
        FetchingMailSettingsBuilder(
            resources = get<StringsResourceManager>(),
            fetchingMailSettingsOptionsMapper = get<FetchingMailSettingsOptionsMapper>(),
        )
    }

    factory<SearchSettingsContract.SettingsBuilder> {
        SearchSettingBuilder(
            resources = get<StringsResourceManager>(),
        )
    }

    viewModel { params ->
        SyncAndNotificationSettingsViewModel(
            accountId = params.get(),
        )
    }

    factory<SyncAndNotificationSettingsContract.SettingsBuilder> {
        SyncAndNotificationSettingsBuilder(
            resources = get<StringsResourceManager>(),
        )
    }

    viewModel { params ->
        ReadingMailSettingsViewModel(
            accountId = params.get(),
            getAccountName = get(),
            getLegacyAccount = get(),
            updateReadMailSettings = get(),
            resources = get(),
            logger = get(),
        )
    }

    viewModel { params ->
        FetchingMailSettingsViewModel(
            accountId = params.get(),
            logger = get(),
            getAccountName = get(),
            getLegacyAccount = get(),
            updateFetchingMailSettings = get(),
            pollingReconciliation = get(),
            fetchingMailSettingsOptionsMapper = get(),
        )
    }

    viewModel { params ->
        SendingMailSettingsViewModel(
            accountId = params.get(),
            logger = get<Logger>(),
            getAccountName = get(),
            getLegacyAccount = get(),
            updateSendingMailSettings = get(),
            optionsMapper = get(),
            accountCapabilities = get(),
        )
    }

    viewModel { params ->
        SearchSettingsViewModel(
            accountId = params.get(),
            getAccountName = get(),
            getLegacyAccount = get(),
            updateSearchSettings = get(),
            logger = get(),
            resources = get(),
        )
    }
}
