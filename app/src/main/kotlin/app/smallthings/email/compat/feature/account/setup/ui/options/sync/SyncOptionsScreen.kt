package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.ViewModel
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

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
    val frequency = screen.choice(lifecycleOwner, context.getString(R.string.account_setup_options_account_check_frequency_label),
        initial.checkFrequencyInMinutes, viewModel.intervals, { minutes ->
            val resources = context.resources
            when {
                minutes == -1 -> resources.getString(R.string.account_setup_options_email_check_frequency_never)
                minutes < 60 -> resources.getQuantityString(R.plurals.account_setup_options_email_check_frequency_minutes, minutes, minutes)
                else -> resources.getQuantityString(R.plurals.account_setup_options_email_check_frequency_hours, minutes / 60, minutes / 60)
            }
        }) {
        viewModel.event(Event.OnCheckFrequencyChanged(it))
    }
    val notificationToggle = SettingsToggleRow(
        context,
        screen.label(context.getString(R.string.account_setup_options_show_notifications_label)),
        null,
        SettingsSwitchMark(context, darkTheme = screen.darkTheme),
        onChanged = { viewModel.event(Event.OnShowNotificationChanged(it)) },
    )
    val notificationGroup = MailFormGroup(context).apply {
        addView(notificationToggle, android.widget.LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
    }.also { screen.add(it) }
    screen.onEnvironmentChanged { environment ->
        notificationGroup.bindPalette(environment.palette, environment.darkTheme)
        notificationToggle.bindToggle(viewModel.state.value.showNotification, true, environment.darkTheme, environment.density)
    }
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            Effect.NavigateNext -> onNext()
        }
    }, render = {
        frequency.bind(it.checkFrequencyInMinutes)
        val environment = screen
        notificationToggle.bindToggle(it.showNotification, true, environment.darkTheme, environment.density)
    })
    return screen
}

internal class SyncOptionsViewModel(
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    override val intervals: List<Int>,
) : BaseViewModel<AccountSyncOptions, Event, Effect>(
    initialState = accountStateRepository.getState().syncOptions?.let {
        if (it.checkFrequencyInMinutes in intervals) it else it.copy(checkFrequencyInMinutes = AccountSyncOptions.DEFAULT_CHECK_MINUTES)
    } ?: AccountSyncOptions(),
    durableEffects = true,
),
    ViewModel {

    override fun event(event: Event) {
        when (event) {
            is Event.OnCheckFrequencyChanged -> if (event.minutes in intervals) {
                updateState { it.copy(checkFrequencyInMinutes = event.minutes) }
            }

            is Event.OnShowNotificationChanged -> updateState { state ->
                state.copy(
                    showNotification = event.showNotification,
                )
            }

            Event.OnNextClicked -> {
                accountStateRepository.setSyncOptions(state.value)
                emitEffect(Effect.NavigateNext)
            }

            Event.OnBackClicked -> emitEffect(Effect.NavigateBack)
        }
    }
}
