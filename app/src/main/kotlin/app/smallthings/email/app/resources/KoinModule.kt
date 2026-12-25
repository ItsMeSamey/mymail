package app.smallthings.email.legacy.resources

import android.content.Context
import app.smallthings.email.android.R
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

class LegacyMailAutocryptStringProvider(private val context: Context) : AutocryptStringProvider {
    override fun transferMessageSubject(): String = context.getString(R.string.ac_transfer_msg_subject)
    override fun transferMessageBody(): String = context.getString(R.string.ac_transfer_msg_body)
}
