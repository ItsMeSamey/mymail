package app.smallthings.email.legacy.autocrypt

import org.koin.dsl.module

val autocryptModule = module {
    single {
        AutocryptTransferMessageCreator(
            stringProvider = get(),
        )
    }
    single { AutocryptDraftStateHeaderParser() }
}
