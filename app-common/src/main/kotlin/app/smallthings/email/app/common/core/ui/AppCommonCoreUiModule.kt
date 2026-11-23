package app.smallthings.email.app.common.core.ui

import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.setting.dialog.DialogSettingViewProvider
import org.koin.dsl.module

val appCommonCoreUiModule = module {
    single<SettingViewProvider> { DialogSettingViewProvider() }
}
