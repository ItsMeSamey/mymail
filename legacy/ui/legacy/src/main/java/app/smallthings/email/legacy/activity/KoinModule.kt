package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract
import app.smallthings.email.legacy.ui.messageview.AttachmentLoadingController
import app.smallthings.email.legacy.ui.messageview.DefaultAttachmentLoadingController
import org.koin.dsl.module

val activityModule = module {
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
