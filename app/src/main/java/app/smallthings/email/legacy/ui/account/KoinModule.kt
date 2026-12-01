package app.smallthings.email.legacy.ui.account

import app.smallthings.email.core.ui.account.AccountFallbackImageProvider
import org.koin.dsl.module

val accountUiModule = module {
    factory { AccountFallbackImageProvider(context = get()) }
    factory { AccountImageModelLoaderFactory(contactPhotoLoader = get(), accountFallbackImageProvider = get()) }
}
