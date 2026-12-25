package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase.ValidateAccountName
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase.ValidateAvatarMonogram
import app.smallthings.email.feature.account.settings.impl.ui.bindWithSettingTransition
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State

internal fun GeneralSettingsContent(
    context: Context,
    accountId: AccountId,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
    onOpenAvatarEditor: (AvatarEditorTarget) -> Unit = {},
): View = bindWithSettingTransition(existingView, state.avatar?.javaClass ?: Unit) {
    provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_general_avatar_title),
        subtitle = state.subtitle,
        settings = builder.build(accountId, state, onEvent, onOpenAvatarEditor),
        onSettingValueChange = { setting ->
            if (setting is SettingValue.Color && setting.id == GeneralSettingId.COLOR) {
                onEvent(Event.OnColorChange(setting.value))
            }
        },
        onBack = { onEvent(Event.OnBackPressed) },
    )
}

internal object GeneralSettingId {
    const val PROFILE = "account_profile"
    const val COLOR = "account_color"
    const val AVATAR_OPTIONS = "account_avatar_options"
    const val AVATAR_MONOGRAM = "account_avatar_monogram"
    const val AVATAR_IMAGE = "account_avatar_image"
    const val AVATAR_ICON = "account_avatar_icon"
}

internal class GeneralSettingsValidator(
    private val accountNameValidator: ValidateAccountName,
    private val avatarMonogramValidator: ValidateAvatarMonogram,
) : GeneralSettingsContract.Validator {
    override fun validateName(name: String) = accountNameValidator(name)

    override fun validateMonogram(monogram: String) = avatarMonogramValidator(monogram)
}
