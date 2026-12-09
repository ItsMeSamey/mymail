package app.smallthings.email.legacy.helper

import android.app.AlarmManager
import android.content.ClipboardManager
import android.content.Context
import app.smallthings.email.legacy.mail.ssl.KeyStoreDirectoryProvider
import org.koin.dsl.module

val helperModule = module {
    single { get<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    single { MessageHelper(resourceProvider = get(), contactRepository = get(), messageListPreferencesManager = get()) }
    factory<KeyStoreDirectoryProvider> { AndroidKeyStoreDirectoryProvider(context = get()) }
    factory { get<Context>().getSystemService(Context.ALARM_SERVICE) as AlarmManager }
    factory<ContactNameProvider> { RealContactNameProvider(contactRepository = get()) }
}
