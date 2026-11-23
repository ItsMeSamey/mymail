package app.smallthings.email.android

import app.smallthings.email.compat.feature.widget.shortcut.LauncherShortcutActivity
import app.smallthings.email.legacy.AppConfig
import app.smallthings.email.legacy.DefaultAppConfig
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.android.auth.TbOAuthConfigurationFactory
import app.smallthings.email.android.dev.developmentModuleAdditions
import app.smallthings.email.android.feature.featureModule
import app.smallthings.email.android.featureflag.emailFeatureFlagModule
import app.smallthings.email.android.provider.providerModule
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider
import app.smallthings.email.android.widget.widgetModule
import app.smallthings.email.app.common.appCommonModule
import app.smallthings.email.core.common.oauth.OAuthConfigurationFactory
import org.koin.core.qualifier.named
import org.koin.dsl.module

val appModule = module {
    includes(emailFeatureFlagModule)
    includes(appCommonModule)

    includes(widgetModule)
    includes(featureModule)
    includes(providerModule)

    single(named("ClientInfoAppName")) { BuildConfig.CLIENT_INFO_APP_NAME }
    single(named("ClientInfoAppVersion")) { BuildConfig.VERSION_NAME }
    single<AppConfig> { appConfig }
    single<OAuthConfigurationFactory> { TbOAuthConfigurationFactory() }

    developmentModuleAdditions()
}

val appConfig = DefaultAppConfig(
    componentsToDisable = listOf(
        MessageCompose::class.java,
        LauncherShortcutActivity::class.java,
        UnreadWidgetProvider::class.java,
        MessageListWidgetProvider::class.java,
    ),
)
