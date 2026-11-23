package app.smallthings.email.legacy.fixture

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.crypto.EncryptionResult
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mailstore.AndroidStorageFilesProviderFactory
import app.smallthings.email.legacy.mailstore.DefaultMessageListRepository
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.mailstore.SchemaDefinitionFactory
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.message.extractors.AttachmentCounter
import app.smallthings.email.legacy.message.extractors.BasicPartInfoExtractor
import app.smallthings.email.legacy.message.extractors.MessageFulltextCreator
import app.smallthings.email.legacy.message.extractors.MessagePreviewCreator
import app.smallthings.email.legacy.message.extractors.extractorModule
import app.smallthings.email.legacy.storage.LegacyMailSchemaDefinitionFactory
import app.smallthings.email.legacy.storage.messages.DefaultMessageStoreFactory
import java.io.File
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.testing.TestLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock

/**
 * Real mail storage with per-test Android database files. No application startup,
 * account discovery, scheduler, network backend factory or notification service is installed.
 */
@OptIn(ExperimentalTime::class)
internal class SqliteControllerEnvironment(targetContext: Context) {
    val context: Context
    private val privateContext: PrivateSqliteContext
    private val localStores = LocalStoreProvider()
    private val settings = SyntheticSettings()
    private val accounts = mock<LegacyAccountManager>()
    private val backends = mock<BackendManager>()
    private val logger = TestLogger()
    private var started = false

    init {
        check(targetContext.packageName == PACKAGE)
        val flags = targetContext.applicationInfo.flags
        check(flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        check(flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(targetContext.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        check(targetContext.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) == PackageManager.PERMISSION_DENIED)
        privateContext = PrivateSqliteContext(targetContext)
        context = privateContext
    }

    fun start() {
        check(!started)
        // A fixture must never replace an application or another harness's global graph.
        check(GlobalContext.getOrNull() == null) { "SQLite fixture requires an empty DI context" }
        Log.logger = logger
        BinaryTempFileBody.setTempDirectory(context.cacheDir)
        startKoin {
            modules(
                extractorModule,
                module {
                    single<Context> { this@SqliteControllerEnvironment.context }
                    single<GeneralSettingsManager> { settings }
                    single<LegacyAccountManager> { accounts }
                    single<BackendManager> { backends }
                    single<LocalMessageUidPrefixProvider> { SqliteUidPrefix() }
                    single<Clock> { Clock.System }
                    single { localStores }
                    single<StorageFilesProviderFactory> { AndroidStorageFilesProviderFactory(context) }
                    single<SchemaDefinitionFactory> { LegacyMailSchemaDefinitionFactory() }
                    single<MessageStoreFactory> {
                        DefaultMessageStoreFactory(
                            accountManager = get(), localStoreProvider = get(),
                            storageFilesProviderFactory = get(), basicPartInfoExtractor = get<BasicPartInfoExtractor>(),
                            generalSettingsManager = get(), localMessageUidPrefixProvider = get(),
                        )
                    }
                    single { MessageStoreManager(get()) }
                    single<MessageListRepository> { DefaultMessageListRepository(get()) }
                    single {
                        SaveMessageDataCreator(
                            object : EncryptionExtractor {
                                override fun extractEncryption(message: Message): EncryptionResult? = null
                            },
                            MessagePreviewCreator.newInstance(),
                            MessageFulltextCreator.newInstance(),
                            AttachmentCounter.newInstance(),
                        )
                    }
                },
            )
        }
        started = true
    }

    /** Call only after test workers, listeners and the real controller have stopped. */
    fun close(accountId: AccountId, store: LocalStore?) {
        try {
            if (store != null) {
                check(localStores.getInstance(accountId) === store) { "Refusing to close another fixture store" }
                privateContext.requireOwned(context.getDatabasePath("$accountId.db"))
                store.database.delete()
                localStores.removeInstance(accountId)
            }
        } finally {
            if (started) {
                stopKoin()
                started = false
            }
            privateContext.deleteOwnedRoot()
        }
    }

    private class SyntheticSettings : GeneralSettingsManager {
        private val config = MutableStateFlow(GeneralSettings(
            platformConfigProvider = object : PlatformConfigProvider { override val isDebug = false },
        ))
        override fun getConfig(): GeneralSettings = config.value
        override fun getConfigFlow(): Flow<GeneralSettings> = config
        override fun save(config: GeneralSettings) { this.config.value = config }
        @Suppress("DEPRECATION")
        override fun getSettings(): GeneralSettings = getConfig()
        @Suppress("DEPRECATION")
        override fun getSettingsFlow(): Flow<GeneralSettings> = getConfigFlow()
    }

    private class PrivateSqliteContext(base: Context) : ContextWrapper(base) {
        private val fixtureParent = File(base.filesDir, "sqlite-controller-fixtures").canonicalFile
        private val root = File(fixtureParent, UUID.randomUUID().toString()).canonicalFile.apply {
            check(parentFile == fixtureParent)
            check(mkdirs())
        }

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory("files")
        override fun getCacheDir(): File = directory("cache")
        override fun getNoBackupFilesDir(): File = directory("no-backup")

        override fun getDatabasePath(name: String): File {
            require(name.isNotBlank() && File(name).name == name && name != "." && name != "..")
            return File(directory("databases"), name).also(::requireOwned)
        }

        override fun openOrCreateDatabase(
            name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
        ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

        override fun openOrCreateDatabase(
            name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?,
        ): SQLiteDatabase {
            require(mode == Context.MODE_PRIVATE)
            return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }

        override fun deleteDatabase(name: String): Boolean = SQLiteDatabase.deleteDatabase(getDatabasePath(name))

        fun requireOwned(file: File) {
            check(file.canonicalPath.startsWith(root.canonicalPath + File.separator))
        }

        fun deleteOwnedRoot() {
            check(root.parentFile == fixtureParent)
            check(root.deleteRecursively()) { "Unable to remove synthetic SQLite fixture" }
        }

        private fun directory(name: String): File = File(root, name).apply {
            requireOwned(this)
            check(isDirectory || mkdirs())
        }
    }

    companion object {
        const val PACKAGE = "app.smallthings.email.sqlite.tests"
    }
}
