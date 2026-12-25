package app.smallthings.email.feature.mail.message.list.internal

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalDeleteOperationDecider
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.mail.message.list.deletesImmediatelyFrom
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.BuildSwipeActions
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.CreateArchiveFolder
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.GetAccountFolders
import app.smallthings.email.feature.mail.message.list.internal.domain.usecase.SetArchiveFolder
import app.smallthings.email.feature.mail.message.list.internal.ui.dialog.SetupArchiveFolderDialogFragment
import app.smallthings.email.feature.mail.message.list.internal.ui.dialog.SetupArchiveFolderDialogViewModel
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureMessageListModule = module {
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
    single<LocalDeleteOperationDecider> {
        DefaultLocalDeleteOperationDecider(
            accountManager = get(),
        )
    }
    single<LocalMessageUidPrefixProvider> { DefaultLocalMessageUidPrefixProvider() }
}

internal class DefaultLocalDeleteOperationDecider(
    private val accountManager: LegacyAccountManager,
) : LocalDeleteOperationDecider {
    override fun isDeleteImmediately(
        accountId: AccountId,
        folderId: Long,
    ): Boolean {
        val account = accountManager.findById(accountId) ?: error("Account not found $accountId")

        return account.deletesImmediatelyFrom(folderId)
    }
}
