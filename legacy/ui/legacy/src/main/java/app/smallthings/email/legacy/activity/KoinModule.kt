package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract
import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.legacy.ui.messageview.AttachmentLoadingController
import app.smallthings.email.legacy.ui.messageview.DefaultAttachmentLoadingController
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module

val activityModule = module {
    single<McpAppNavigation> {
        LegacyMcpAppNavigation(
            application = androidApplication(),
            activities = get(),
            accounts = get(),
            stores = get(),
            controller = get(),
        )
    }
    single {
        MessageLoaderHelperFactory(
            messageViewInfoExtractorFactory = get(),
            messageReaderHtmlSettingsProvider = get(),
            messageComposerHtmlSettingsProvider = get(),
            accountManager = get(),
            localStoreProvider = get(),
        )
    }
    factory<AttachmentLoadingController> {
        DefaultAttachmentLoadingController(messagingController = get())
    }
    single<FeatureLauncherExternalContract.AccountManageIdentitiesLauncher> {
        DefaultAccountManageIdentitiesLauncher()
    }
}
