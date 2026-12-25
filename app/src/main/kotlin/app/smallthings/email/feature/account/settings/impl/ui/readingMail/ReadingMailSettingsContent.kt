package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import android.content.Context
import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.State

internal fun ReadingMailSettingsContent(
    context: Context,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
): View = provider.bindView(
    existingView = existingView,
    context = context,
    title = context.getString(R.string.account_settings_reading_mail),
    subtitle = state.subtitle,
    settings = builder.build(state = state, onEvent = onEvent),
    onSettingValueChange = { setting ->
        if (setting is SettingValue.Select) onEvent(Event.OnShowPicturesChange(setting.value))
    },
    onBack = { onEvent(Event.OnBackPressed) },
)

object ReadingMailSettingId {
    const val SHOW_PICTURES = "show_pictures"
}
