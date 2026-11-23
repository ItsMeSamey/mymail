package app.smallthings.email.legacy.backends

import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.imap.BackendIdleRefreshManager
import app.smallthings.email.legacy.backend.imap.SystemAlarmManager
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.backend.api.BackendFactory
import org.koin.core.qualifier.named
import org.koin.dsl.module

val backendsModule = module {
    single {
        val developmentBackends = get<Map<String, BackendFactory>>(named("developmentBackends"))
        BackendManager(
            backendFactories = mapOf(
                "imap" to get<ImapBackendFactory>(),
                "pop3" to get<Pop3BackendFactory>(),
            ) + developmentBackends,
            accountManager = get(),
        )
    }
    single<ImapBackendFactory> {
        DefaultImapBackendFactory(
            accountManager = get(),
            powerManager = get(),
            idleRefreshManager = get(),
            backendStorageFactory = get(),
            trustedSocketFactory = get(),
            context = get(),
            clientInfoAppName = get(named("ClientInfoAppName")),
            clientInfoAppVersion = get(named("ClientInfoAppVersion")),
            clientIdPreferenceManager = get(),
        )
    }
    single<SystemAlarmManager> { AndroidAlarmManager(context = get(), alarmManager = get()) }
    single<IdleRefreshManager> { BackendIdleRefreshManager(alarmManager = get()) }
    single<Pop3BackendFactory> {
        DefaultPop3BackendFactory(
            accountManager = get(),
            backendStorageFactory = get(),
            trustedSocketFactory = get(),
        )
    }
    single<OAuth2TokenProviderFactory> { RealOAuth2TokenProviderFactory(context = get()) }
}
