package app.smallthings.email.legacy.resources

import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.autocrypt.AutocryptStringProvider
import org.koin.dsl.module

val resourcesModule = module {
    single<CoreResourceProvider> {
        LegacyMailCoreResourceProvider(
            context = get(),
        )
    }
    single<AutocryptStringProvider> {
        LegacyMailAutocryptStringProvider(
            context = get(),
        )
    }
}
