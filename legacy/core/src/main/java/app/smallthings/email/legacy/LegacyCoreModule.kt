package app.smallthings.email.legacy

import android.content.Context
import app.smallthings.email.compat.core.android.common.coreCommonAndroidModule
import app.smallthings.email.legacy.autocrypt.autocryptModule
import app.smallthings.email.legacy.controller.controllerModule
import app.smallthings.email.legacy.controller.push.controllerPushModule
import app.smallthings.email.legacy.crypto.openPgpModule
import app.smallthings.email.legacy.helper.Contacts
import app.smallthings.email.legacy.helper.DefaultTrustedSocketFactory
import app.smallthings.email.legacy.helper.helperModule
import app.smallthings.email.legacy.job.jobModule
import app.smallthings.email.legacy.mail.ssl.LocalKeyStore
import app.smallthings.email.legacy.mail.ssl.TrustManagerFactory
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.legacyMailStoreModule
import app.smallthings.email.legacy.message.extractors.extractorModule
import app.smallthings.email.legacy.message.html.htmlModule
import app.smallthings.email.legacy.message.quote.quoteModule
import app.smallthings.email.legacy.notification.coreNotificationModule
import app.smallthings.email.legacy.power.powerModule
import app.smallthings.email.legacy.preferences.preferencesModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.GlobalScope
import app.smallthings.email.core.android.network.coreAndroidNetworkModule
import app.smallthings.email.core.preference.storage.DefaultStorageProvider
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.storage.legacy.featureAccountStorageLegacyModule
import org.koin.core.qualifier.named
import org.koin.dsl.module

val legacyCoreModule = module {
    includes(
        coreCommonAndroidModule,
        coreAndroidNetworkModule,
        openPgpModule,
        autocryptModule,
        legacyMailStoreModule,
        extractorModule,
        htmlModule,
        quoteModule,
        coreNotificationModule,
        controllerModule,
        controllerPushModule,
        jobModule,
        helperModule,
        preferencesModule,
        powerModule,
        featureAccountStorageLegacyModule,
    )

    single<CoroutineScope>(named("AppCoroutineScope")) { GlobalScope }
    single<StorageProvider> {
        DefaultStorageProvider(
            storagePersister = get(),
        )
    }
    single { get<Context>().resources }
    single { get<Context>().contentResolver }
    single { LocalStoreProvider() }
    single { Contacts() }
    single { LocalKeyStore(directoryProvider = get()) }
    single { TrustManagerFactory.createInstance(get()) }
    single { LocalKeyStoreManager(get()) }
    single<TrustedSocketFactory> { DefaultTrustedSocketFactory(get(), get()) }
    factory { EmailAddressValidator() }
}
