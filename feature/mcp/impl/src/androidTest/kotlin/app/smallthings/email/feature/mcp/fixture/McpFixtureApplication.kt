package app.smallthings.email.feature.mcp.fixture

import android.Manifest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mcp.android.McpEndpoint
import app.smallthings.email.feature.mcp.runtime.McpRuntime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.koin.core.context.startKoin
import org.koin.dsl.module

/** Lives only in the isolated library test APK. There is no real-backend fallback. */
class McpFixtureApplication : Application() {
    internal lateinit var backend: SyntheticMailBackend
        private set
    internal lateinit var runtime: McpRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        check(packageName == PACKAGE)
        check(applicationInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        check(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
        check(checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) == PackageManager.PERMISSION_DENIED)
        backend = SyntheticMailBackend()
        runtime = McpRuntime(this, backend, EmptyAccounts(), connectedAccountIds = { setOf(SyntheticMailBackend.ACCOUNT_ID) })
        startKoin { modules(module { single<McpEndpoint> { runtime } }) }
    }

    companion object {
        const val PACKAGE = "app.smallthings.email.mcp.tests"
    }
}

/** Runtime's local account directory is unused by this fixture; it cannot discover device accounts. */
private class EmptyAccounts : LegacyAccountManager {
    override fun findAll(): List<LegacyAccount> = emptyList()
    override fun observeAll(): Flow<List<LegacyAccount>> = flowOf(emptyList())
    override fun findById(accountId: AccountId): LegacyAccount? = null
    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = flowOf(null)
    override fun moveAccount(accountId: AccountId, newPosition: Int) = error("Synthetic fixture only")
    override suspend fun create(account: LegacyAccount) = error("Synthetic fixture only")
    override fun createSync(account: LegacyAccount) = error("Synthetic fixture only")
    override suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        error("Synthetic fixture only")
    override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? =
        error("Synthetic fixture only")
}
