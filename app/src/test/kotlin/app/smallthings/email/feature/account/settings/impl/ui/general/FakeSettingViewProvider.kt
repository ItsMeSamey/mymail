package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.core.ui.setting.emptySettings

internal class FakeSettingViewProvider : SettingViewProvider {
    var back: () -> Unit = {}
    var shown: Settings = emptySettings()
    override fun createView(
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String?,
        actions: List<View>,
    ): View {
        back = onBack
        shown = settings
        return View(context)
    }
}
