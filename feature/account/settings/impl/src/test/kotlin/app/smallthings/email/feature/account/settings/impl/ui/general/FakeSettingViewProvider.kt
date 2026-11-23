package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.setting.Settings

internal class FakeSettingViewProvider : SettingViewProvider {
    var back: () -> Unit = {}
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
        return View(context)
    }
}
