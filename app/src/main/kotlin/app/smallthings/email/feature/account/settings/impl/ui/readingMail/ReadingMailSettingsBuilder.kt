package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.settings.impl.ui.AccountPageOptions

class ReadingMailSettingsBuilder(
    private val resources: StringsResourceManager,
) : ReadingMailSettingsContract.SettingsBuilder {
    private val options = AccountPageOptions.reading.choices(resources)

    override fun build(
        state: ReadingMailSettingsContract.State,
        onEvent: (ReadingMailSettingsContract.Event) -> Unit,
    ): Settings = persistentListOf(
        SettingValue.Select(
            id = ReadingMailSettingId.SHOW_PICTURES,
            title = { resources.stringResource(R.string.account_settings_show_pictures_label) },
            description = { null },
            icon = { null },
            value = state.showPictures,
            options = options,
        ),
    )
}
