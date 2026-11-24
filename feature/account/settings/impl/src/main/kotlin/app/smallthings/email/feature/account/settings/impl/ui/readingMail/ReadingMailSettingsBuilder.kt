package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.feature.account.settings.R

class ReadingMailSettingsBuilder(
    private val resources: StringsResourceManager,
) : ReadingMailSettingsContract.SettingsBuilder {
    override fun build(
        state: ReadingMailSettingsContract.State,
        onEvent: (ReadingMailSettingsContract.Event) -> Unit,
    ): Settings = persistentListOf(alwaysShowImage(value = state.showPictures))

    private val selectOptions = persistentListOf(
        SelectOption(ShowPictures.NEVER.name) {
            resources.stringResource(R.string.account_settings_show_pictures_never)
        },
        SelectOption(ShowPictures.ALWAYS.name) {
            resources.stringResource(R.string.account_settings_show_pictures_always)
        },
        SelectOption(ShowPictures.ONLY_FROM_CONTACTS.name) {
            resources.stringResource(R.string.account_settings_show_pictures_only_from_contacts)
        },
    )

    private fun alwaysShowImage(value: SelectOption): Setting = SettingValue.Select(
        id = ReadingMailSettingId.SHOW_PICTURES,
        title = { resources.stringResource(R.string.account_settings_show_pictures_label) },
        description = { null },
        icon = { null },
        displayValueAsSecondaryText = true,
        value = value,
        options = selectOptions,
    )
}
