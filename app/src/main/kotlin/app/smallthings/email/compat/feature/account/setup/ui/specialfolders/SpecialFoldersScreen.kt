package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.ViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.android.R as CommonR

fun SpecialFoldersScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: (isManualSetup: Boolean) -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) },
        onNext = { viewModel.event(Event.OnNextClicked) })
    val status = screen.status()
    val retry = screen.button(context.getString(R.string.account_setup_native_retry)) {
        viewModel.event(Event.OnRetryClicked)
    }.also { screen.add(it) }
    val description = screen.label(context.getString(R.string.account_setup_special_folders_form_description))
        .also { screen.add(it) }
    val initial = viewModel.state.value.formState
    val archive = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_special_folders_archive_folder_label),
        initial.selectedArchiveSpecialFolderOption, initial.options.archiveSpecialFolderOptions,
        { it.toResourceString(context.resources) }) { viewModel.event(FormEvent.ArchiveFolderChanged(it)) }
    val drafts = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_special_folders_drafts_folder_label),
        initial.selectedDraftsSpecialFolderOption, initial.options.draftsSpecialFolderOptions,
        { it.toResourceString(context.resources) }) { viewModel.event(FormEvent.DraftsFolderChanged(it)) }
    val sent = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_special_folders_sent_folder_label),
        initial.selectedSentSpecialFolderOption, initial.options.sentSpecialFolderOptions,
        { it.toResourceString(context.resources) }) { viewModel.event(FormEvent.SentFolderChanged(it)) }
    val spam = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_special_folders_spam_folder_label),
        initial.selectedSpamSpecialFolderOption, initial.options.spamSpecialFolderOptions,
        { it.toResourceString(context.resources) }) { viewModel.event(FormEvent.SpamFolderChanged(it)) }
    val trash = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_special_folders_trash_folder_label),
        initial.selectedTrashSpecialFolderOption, initial.options.trashSpecialFolderOptions,
        { it.toResourceString(context.resources) }) { viewModel.event(FormEvent.TrashFolderChanged(it)) }
    val note = screen.label(context.getString(R.string.account_setup_special_folders_form_description_automatic), 12f)
        .also { screen.add(it) }
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            is Effect.NavigateNext -> onNext(it.isManualSetup)
        }
    }, render = { state ->
        val error = state.error
        val message = when {
            error != null -> {
                val title = context.getString(R.string.account_setup_special_folders_error_message)
                val server = (error as? SpecialFoldersContract.Failure.LoadFoldersFailed)?.messageFromServer
                if (server == null) title else title + "\n" +
                    context.getString(CommonR.string.account_common_error_server_message, server)
            }
            state.isLoading -> context.getString(R.string.account_setup_special_folders_loading_message)
            state.isSuccess -> context.getString(R.string.account_setup_special_folders_success_message)
            else -> null
        }
        status.bind(state.isLoading, message, error != null)
        retry.visibility = if (error != null) View.VISIBLE else View.GONE
        val showForm = !state.isLoading && error == null && !state.isSuccess
        description.visibility = if (showForm) View.VISIBLE else View.GONE
        note.visibility = description.visibility
        screen.nextButton.visibility = if (state.isManualSetup && !state.isLoading) View.VISIBLE else View.GONE
        val values = state.formState
        archive.bind(values.selectedArchiveSpecialFolderOption, values.options.archiveSpecialFolderOptions, visible = showForm)
        drafts.bind(values.selectedDraftsSpecialFolderOption, values.options.draftsSpecialFolderOptions, visible = showForm)
        sent.bind(values.selectedSentSpecialFolderOption, values.options.sentSpecialFolderOptions, visible = showForm)
        spam.bind(values.selectedSpamSpecialFolderOption, values.options.spamSpecialFolderOptions, visible = showForm)
        trash.bind(values.selectedTrashSpecialFolderOption, values.options.trashSpecialFolderOptions, visible = showForm)
    }, initialize = { viewModel.event(Event.LoadSpecialFolderOptions) })
    return screen
}
