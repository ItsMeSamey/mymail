package app.smallthings.email.legacy.contacts

import android.content.Context
import android.view.ContextThemeWrapper
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import org.koin.dsl.module

val contactsModule = module {
    single { ContactLetterExtractor() }
    factory {
        val context = ContextThemeWrapper(get<Context>(), get<ThemeManager>().appThemeResourceId)
        ContactLetterBitmapCreator(letterExtractor = get(), context = context)
    }
    factory { ContactPhotoLoader(contentResolver = get(), contactRepository = get()) }
    factory { ContactPictureLoader(context = get(), contactLetterBitmapCreator = get()) }
    factory { ContactImageBitmapDecoderFactory(contactPhotoLoader = get()) }
}
