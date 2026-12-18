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
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Role
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.ViewModel
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy.Input
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersPolicy.flags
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
    val labels = intArrayOf(R.string.account_setup_special_folders_archive_folder_label,
        R.string.account_setup_special_folders_drafts_folder_label, R.string.account_setup_special_folders_sent_folder_label,
        R.string.account_setup_special_folders_spam_folder_label, R.string.account_setup_special_folders_trash_folder_label)
    val choices = Role.entries.map { role ->
        screen.choice(lifecycleOwner, context.getString(labels[role.ordinal]), initial[role], role.offered(initial.options),
            { it.toResourceString(context.resources) }) { viewModel.event(FormEvent(role, it)) }
    }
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
        val plan = SpecialFoldersPolicy.plan(Input.Render, state.flags)
        val statusCode = plan and 3
        val message = when (statusCode) {
            1 -> {
                val title = context.getString(R.string.account_setup_special_folders_error_message)
                val server = (state.error as? SpecialFoldersContract.Failure.LoadFoldersFailed)?.messageFromServer
                if (server == null) title else title + "\n" +
                    context.getString(CommonR.string.account_common_error_server_message, server)
            }
            2 -> context.getString(R.string.account_setup_special_folders_loading_message)
            3 -> context.getString(R.string.account_setup_special_folders_success_message)
            else -> null
        }
        status.bind(state.isLoading, message, statusCode == 1)
        retry.visibility = if (statusCode == 1) View.VISIBLE else View.GONE
        val showForm = plan and 4 != 0
        description.visibility = if (showForm) View.VISIBLE else View.GONE
        note.visibility = description.visibility
        screen.nextButton.visibility = if (plan and 8 != 0) View.VISIBLE else View.GONE
        val values = state.formState
        for (role in Role.entries) choices[role.ordinal].bind(values[role], role.offered(values.options), visible = showForm)
    }, initialize = { viewModel.event(Event.LoadSpecialFolderOptions) })
    return screen
}
