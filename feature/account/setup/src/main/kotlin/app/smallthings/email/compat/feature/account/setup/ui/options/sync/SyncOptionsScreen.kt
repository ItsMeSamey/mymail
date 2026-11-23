package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.setup.R
import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailCheckFrequency
import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailDisplayCount
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.ViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow

internal fun SyncOptionsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) },
        onNext = { viewModel.event(Event.OnNextClicked) }, scrollHeader = true)
    screen.section(context.getString(R.string.account_setup_options_section_sync_options))
    val initial = viewModel.state.value
    val frequency = screen.choice(context.getString(R.string.account_setup_options_account_check_frequency_label),
        initial.checkFrequency, EmailCheckFrequency.all(), { it.toResourceString(context.resources) }) {
        viewModel.event(Event.OnCheckFrequencyChanged(it))
    }
    val displayCount = screen.choice(context.getString(R.string.account_setup_options_email_display_count_label),
        initial.messageDisplayCount, EmailDisplayCount.all(), { it.toResourceString(context.resources) }) {
        viewModel.event(Event.OnMessageDisplayCountChanged(it))
    }
    val notificationToggle = NativeToggleRow(
        context,
        screen.label(context.getString(R.string.account_setup_options_show_notifications_label)),
        null,
        NativeMaterialSwitchView(context, screen.environment.colors.switchPalette),
        onChanged = { viewModel.event(Event.OnShowNotificationChanged(it)) },
    )
    val groupRecipe = screen.appearance.groupSurfaces.settingsGroup
    val notificationGroup = groupRecipe.create(context).apply {
        addRow(notificationToggle, NativeGroupLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
    }.also { screen.add(it) }
    screen.onEnvironmentChanged { environment ->
        groupRecipe.bind(notificationGroup, environment.colors)
        notificationToggle.bindToggle(viewModel.state.value.showNotification, true,
            environment.textDensity.density, environment.colors.ink, environment.colors.switchPalette)
    }
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            Effect.NavigateNext -> onNext()
        }
    }, render = {
        frequency.bind(it.checkFrequency)
        displayCount.bind(it.messageDisplayCount)
        val environment = screen.environment
        notificationToggle.bindToggle(it.showNotification, true,
            environment.textDensity.density, environment.colors.ink, environment.colors.switchPalette)
    }, initialize = { viewModel.event(Event.LoadAccountState) })
    return screen
}
