package app.smallthings.email.legacy

import android.app.Application
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.preferences.TestStoragePersister
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.common.inject.factoryListOf
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.storage.StoragePersister
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.logging.Log
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.kotlin.mock

open class LegacyUiTestApp : Application() {
    override fun onCreate() = startTestApplication()

    protected fun startTestApplication(
        startupModules: List<Module> = emptyList(),
        prepareStartup: () -> Unit = {},
    ) {
        Core.earlyInit()

        super.onCreate()

        Log.logger = logger
        DI.start(
            application = this,
            modules = legacyCoreModule + legacyCommonAppModules + legacyUiModules + legacyUiTestModule + startupModules,
            allowOverride = true,
        )

        LegacyMail.init()
        prepareStartup()
        Core.init(this)
    }

    companion object {
        val logger: Logger = TestLogger()
    }
}

private val legacyUiTestModule = module {
    single<Logger> { LegacyUiTestApp.logger }
    single<LogLevelProvider> { LogLevelProvider { LogLevel.DEBUG } }
    single<Logger>(named("syncDebug")) { LegacyUiTestApp.logger }
    single<DebugLogConfigurator> { mock() }
    single<LoggingControl> { mock() }
    single<AppConfig> { DefaultAppConfig(componentsToDisable = emptyList()) }
    single<CoreResourceProvider> { UiTestCoreResourceProvider() }
    single<StoragePersister> {
        TestStoragePersister(
            logger = get(),
        )
    }
    single<AccountDefaultsProvider> { mock<AccountDefaultsProvider>() }
    single<ContactPictureLoader> { mock() }
    single<LegacyAccountManager> { mock() }
    single<PlatformConfigProvider> { UiTestPlatformConfigProvider() }
    single<CssVariableNameProvider> { mock() }
    single<CssClassNameProvider> { mock() }
    factoryListOf<CssStyleProvider>()
}

class UiTestPlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean
        get() = true
}
