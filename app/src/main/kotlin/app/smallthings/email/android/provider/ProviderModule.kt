package app.smallthings.email.android.provider

import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.legacy.preferences.FilePrefixProvider
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.binds
import org.koin.dsl.module

internal val providerModule = module {
    single {
        TbAppNameProvider(androidContext())
    } binds arrayOf(AppNameProvider::class, BrandNameProvider::class, FilePrefixProvider::class)

    single<ThemeProvider> { TbThemeProvider() }

    single<NotificationIconResourceProvider> {
        TbAppIconNotificationProvider()
    }

}

class TbAppIconNotificationProvider : NotificationIconResourceProvider {
    override val pushNotificationIcon: Int
        get() = app.smallthings.email.android.R.drawable.ic_logo_email_white
}
