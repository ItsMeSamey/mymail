package app.smallthings.email.android.dev

import app.smallthings.email.android.BuildConfig
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class DeliveryDemoAccountTest {
    @Test
    fun persistedDemoAccountUsesBundledOfflineMailboxWithoutDeveloperBindings() {
        val accountId = AccountIdFactory.of("5d403cbb-7322-47fb-9f63-0126025ac351")
        val demoSettings = ServerSettings(
            type = "demo",
            host = "fixture.invalid",
            port = 0,
            connectionSecurity = ConnectionSecurity.NONE,
            authenticationType = AuthType.NONE,
            username = "",
            password = null,
            clientCertificateAlias = null,
        )
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        whenever(account.incomingServerSettings).thenReturn(demoSettings)
        whenever(account.outgoingServerSettings).thenReturn(demoSettings)
        whenever(account.isFinishedSetup).thenReturn(true)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findById(accountId)).thenReturn(account)

        val folderUpdater = mock<BackendFolderUpdater>()
        val storage = mock<BackendStorage>()
        whenever(storage.getFolderServerIds()).thenReturn(emptyList())
        whenever(storage.createFolderUpdater()).thenReturn(folderUpdater)
        val storageFactory = mock<BackendStorageFactory>()
        whenever(storageFactory.createBackendStorage(accountId)).thenReturn(storage)

        val app = koinApplication {
            modules(module {
                single<BackendStorageFactory> { storageFactory }
                developmentModuleAdditions()
            })
        }
        try {
            assertEquals("delivery", BuildConfig.BUILD_TYPE)
            assertFalse(BuildConfig.DEBUG)
            val factories = app.koin.get<Map<String, BackendFactory>>(named("developmentBackends"))
            assertEquals(setOf("demo"), factories.keys)
            assertEquals(emptyList(), app.koin.get<List<AutoDiscovery>>(named("extraAutoDiscoveries")))
            assertNull(app.koin.getOrNull<CatalogFeatureFlagProvider>(named(InjectQualifier.InMemory)))

            val manager = BackendManager(factories, accounts)
            val backend = assertIs<DemoBackend>(manager.getActiveBackendOrNull(accountId))
            assertFalse(backend.isPushCapable)
            backend.refreshFolderList()
            verify(storageFactory).createBackendStorage(accountId)
            verify(folderUpdater).createFolders(argThat { any { it.serverId == "inbox" && it.type == FolderType.INBOX } })
        } finally {
            app.close()
        }
    }
}
