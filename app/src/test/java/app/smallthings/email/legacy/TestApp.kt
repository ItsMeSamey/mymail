package app.smallthings.email.legacy

import android.app.Application
import androidx.work.WorkManager
import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.ControllerExtension
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.notification.NotificationActionCreator
import app.smallthings.email.legacy.notification.NotificationResourceProvider
import app.smallthings.email.legacy.notification.NotificationStrategy
import app.smallthings.email.legacy.notification.TestNotificationIconResourceProvider
import app.smallthings.email.legacy.storage.storageModule
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.preferences.TestStoragePersister
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.common.inject.factoryListOf
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.storage.StoragePersister
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.core.FakeAccountDefaultsProvider
import app.smallthings.email.legacy.core.mailstore.folder.FakeLocalMessageUidPrefixProvider
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.logging.Log
import kotlinx.coroutines.flow.flowOf
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class TestApp : Application() {
    override fun onCreate() {
        Core.earlyInit()

        super.onCreate()

        Log.logger = logger
        DI.start(
            application = this,
            modules = legacyCoreModule + storageModule + legacyCoreTestModule,
            allowOverride = true,
        )

        LegacyMail.init()
        // Each test owns its Koin lifetime. Initialize local mail storage and components here
        // without starting the process-lifetime notification restore job.
        BinaryTempFileBody.setTempDirectory(cacheDir)
        Core.setServicesEnabled(this)
    }

    companion object {
        val logger: Logger = TestLogger()
    }
}

private val legacyCoreTestModule = module {
    single<Logger> { TestApp.logger }
    single<LogLevelProvider> { LogLevelProvider { LogLevel.DEBUG } }
    single<Logger>(named("syncDebug")) { TestApp.logger }
    single<DebugLogConfigurator> { mock() }
    single<LoggingControl> { mock() }
    single<AppConfig> { DefaultAppConfig(emptyList()) }
    single { mock<CoreResourceProvider>() }
    single { mock<EncryptionExtractor>() }
    single<StoragePersister> { TestStoragePersister(logger = get()) }
    single { mock<BackendManager>() }
    single { mock<NotificationResourceProvider>() }
    single { mock<NotificationActionCreator>() }
    single { mock<NotificationStrategy>() }
    single(named("controllerExtensions")) { emptyList<ControllerExtension>() }
    single<AccountDefaultsProvider> { FakeAccountDefaultsProvider() }
    single { mock<WorkManager>() }
    single<OutboxFolderManager> { FakeOutboxFolderManager() }
    single<LegacyAccountManager> {
        mock {
            whenever(it.observeAll()).doReturn(flowOf(emptyList()))
        }
    }
    single<AvatarImageRepository> { mock() }
    single<NotificationIconResourceProvider> { TestNotificationIconResourceProvider() }
    single<PlatformConfigProvider> { FakePlatformConfigProvider() }
    single<CssVariableNameProvider> { mock() }
    single<CssClassNameProvider> {
        mock {
            whenever(it.plainTextMessagePreClassName).doReturn("k9mail")
        }
    }
    factoryListOf<CssStyleProvider>()
    single<NotificationResourceProvider> { mock() }
    single<LocalMessageUidPrefixProvider> { FakeLocalMessageUidPrefixProvider() }
}

class FakePlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean
        get() = true
}
