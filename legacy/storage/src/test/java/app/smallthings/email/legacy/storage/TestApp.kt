package app.smallthings.email.legacy.storage

import android.app.Application
import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.AppConfig
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.DefaultAppConfig
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.legacyCoreModule
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister
import app.smallthings.email.legacy.storage.messages.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.storage.StoragePersister
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.legacy.logging.Log
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.kotlin.mock

class TestApp : Application() {
    override fun onCreate() {
        Core.earlyInit()

        super.onCreate()

        Log.logger = logger
        DI.start(
            application = this,
            modules = legacyCoreModule + storageModule + testModule,
        )

        LegacyMail.init()
        Core.init(this)
    }

    companion object {
        val logger: Logger = TestLogger()
    }
}

val testModule = module {
    single<Logger> { TestApp.logger }
    single<LogLevelProvider> { LogLevelProvider { LogLevel.DEBUG } }
    single<Logger>(named("syncDebug")) { TestApp.logger }
    single<DebugLogConfigurator> { mock() }
    single<LoggingControl> { mock() }
    single<AppConfig> { DefaultAppConfig(emptyList()) }
    single { mock<CoreResourceProvider>() }
    single { mock<EncryptionExtractor>() }
    single<StoragePersister> { LegacyMailStoragePersister(get(), get()) }
    single { mock<BackendManager>() }
    single<AccountDefaultsProvider> { mock<AccountDefaultsProvider>() }
    single<LegacyAccountManager> { mock() }
    single<NotificationIconResourceProvider> {
        object : NotificationIconResourceProvider {
            override val pushNotificationIcon: Int = 0
        }
    }
    single<PlatformConfigProvider> { FakePlatformConfigProvider() }
    single<LocalMessageUidPrefixProvider> { FakeLocalMessageUidPrefixProvider() }
}

class FakePlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean
        get() = true
}
