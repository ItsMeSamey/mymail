package app.smallthings.email.legacy.ui.base

import app.smallthings.email.legacy.ui.base.locale.SystemLocaleManager
import app.smallthings.email.core.ui.animation.manager.AnimationManager
import app.smallthings.email.core.ui.animation.manager.DefaultAnimationManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import app.smallthings.email.core.ui.theme.api.ThemeManager as ThemeManagerApi

val uiBaseModule = module {
    single {
        ThemeManager(
            context = get(),
            themeProvider = get(),
            generalSettingsManager = get(),
            appCoroutineScope = get(named("AppCoroutineScope")),
        )
    } bind ThemeManagerApi::class
    single<AnimationManager> {
        DefaultAnimationManager()
    }
    single { AppLanguageManager(systemLocaleManager = get(), displayCoreSettingsPreferenceManager = get()) }
    single { SystemLocaleManager(context = get()) }
}
