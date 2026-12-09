package app.smallthings.email.core.android.common.resources

import app.smallthings.email.core.common.resources.StringsResourceManager
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.dsl.module

internal val resourcesAndroidModule: Module = module {
    single<StringsResourceManager> { AndroidResourceManager(context = androidApplication()) }
}
