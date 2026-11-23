package app.smallthings.email.feature.mail.message.list.internal

import app.smallthings.email.core.common.inject.getList
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.BuildSwipeActions
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.CreateArchiveFolder
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.GetAccountFolders
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.GetMessageListPreferences
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.GetSortCriteriaPerAccount
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.SetArchiveFolder
import app.smallthings.email.feature.mail.message.list.internal.ui.MessageListScreenRenderer
import app.smallthings.email.feature.mail.message.list.internal.ui.MessageListViewModel
import app.smallthings.email.feature.mail.message.list.internal.ui.dialog.SetupArchiveFolderDialogFragment
import app.smallthings.email.feature.mail.message.list.internal.ui.dialog.SetupArchiveFolderDialogViewModel
import app.smallthings.email.feature.mail.message.list.internal.ui.state.machine.MessageListStateMachine
import app.smallthings.email.feature.mail.message.list.internal.ui.state.sideeffect.inject.messageListSideEffectsModule
import app.smallthings.email.feature.mail.message.list.ui.MessageListContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureMessageListModule = module {
    includes(messageListSideEffectsModule)
    factory<DomainContract.UseCase.GetAccountFolders> { GetAccountFolders(remoteFolderQueryRepository = get()) }
    factory<DomainContract.UseCase.CreateArchiveFolder> {
        CreateArchiveFolder(
            accountManager = get(),
            backendStorageFactory = get(),
            specialFolderUpdaterFactory = get(),
            remoteFolderCreatorFactory = get(),
        )
    }
    factory<DomainContract.UseCase.SetArchiveFolder> {
        SetArchiveFolder(
            accountManager = get(),
            backendStorageFactory = get(),
            specialFolderUpdaterFactory = get(),
        )
    }
    factory<DomainContract.UseCase.BuildSwipeActions> {
        BuildSwipeActions(
            generalSettingsManager = get(),
            accountManager = get(),
        )
    }
    viewModel { parameters ->
        SetupArchiveFolderDialogViewModel(
            accountId = parameters.get(),
            logger = get(),
            getAccountFolders = get(),
            createArchiveFolder = get(),
            setArchiveFolder = get(),
            resourceManager = get(),
            generalSettingsManager = get(),
        ) as SetupArchiveFolderDialogContract.ViewModel
    }
    factory<SetupArchiveFolderDialogFragmentFactory> { SetupArchiveFolderDialogFragment.Factory }
    factory<DomainContract.UseCase.GetMessageListPreferences> {
        GetMessageListPreferences(
            displayPreferenceManager = get(),
            interactionPreferenceManager = get(),
        )
    }
    factory<DomainContract.UseCase.GetSortCriteriaPerAccount> {
        GetSortCriteriaPerAccount(
            accountManager = get(),
            getDefaultSortCriteria = get(),
        )
    }
    factory {
        MessageListStateMachine.Factory(logger = get(), clock = get(), debuggingSettingsPreferenceManager = get())
    }
    viewModel<MessageListContract.ViewModel> { parameters ->
        MessageListViewModel(
            logger = get(),
            messageListStateMachineFactory = get(),
            stateSideEffectHandlersFactories = getList { parameters },
            stringsResourceManager = get(),
        )
    }
    single<LocalDeleteOperationDecider> {
        DefaultLocalDeleteOperationDecider(
            accountManager = get(),
        )
    }
    single<LocalMessageUidPrefixProvider> { DefaultLocalMessageUidPrefixProvider() }
    factory<MessageListContract.MessageListScreenRenderer> { MessageListScreenRenderer() }
}
