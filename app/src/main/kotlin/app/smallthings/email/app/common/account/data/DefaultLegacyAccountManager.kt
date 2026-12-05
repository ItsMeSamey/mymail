package app.smallthings.email.app.common.account.data

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.AccountOverviewChoices
import app.smallthings.email.core.android.account.BoundAccount
import app.smallthings.email.core.android.account.ExistingMailboxScopeChangeException
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.account.captureIncomingMailboxScope
import app.smallthings.email.legacy.preferences.ImportedAccountPublisher

@Suppress("TooManyFunctions")
internal class DefaultLegacyAccountManager(
    private val accountStorage: AccountLocalDataSource,
    private val accountCache: LegacyAccountCache,
    private val accountDisplayOrderManager: AccountDisplayOrderManager,
    private val accountFolderUpdater: AccountFolderUpdater,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LegacyAccountManager, ImportedAccountPublisher {

    override fun observeAll(): Flow<List<LegacyAccount>> = observeLoadedAccounts()
        .map { accounts -> accounts.filter { it.isFinishedSetup } }
        .distinctUntilChanged()

    override fun observeById(accountId: AccountId): Flow<LegacyAccount?> =
        observeLoadedAccounts()
            .map { accounts -> accounts.firstOrNull { it.id == accountId } }
            .distinctUntilChanged()

    private val accountLock = ReentrantLock()
    private val accountLifetimes = mutableMapOf<AccountId, Any>()
    private val overviewChoices = MutableStateFlow<Map<AccountId, AccountOverviewChoices>>(emptyMap())
    @Volatile
    private var accountsLoaded = false

    private fun observeLoadedAccounts() = accountCache.observeAll().loadOnStart()

    override fun observeOverviewChoices(accountId: AccountId): Flow<AccountOverviewChoices?> =
        overviewChoices.loadOnStart().map { it[accountId] }.distinctUntilChanged()

    private fun <T> Flow<T>.loadOnStart() = onStart {
        if (!accountsLoaded) {
            withContext(backgroundDispatcher) {
                accountLock.withLock { loadAccountsIfNeeded() }
            }
        }
    }

    override fun findAll(): List<LegacyAccount> = accountLock.withLock {
        loadAccountsIfNeeded()
        accountCache.findAll()
    }

    override fun findById(accountId: AccountId): LegacyAccount? = accountLock.withLock {
        loadAccountsIfNeeded()
        accountCache.findById(accountId)
    }

    override fun bindAccount(accountId: AccountId): BoundAccount? = accountLock.withLock {
        loadAccountsIfNeeded()
        val account = accountCache.findById(accountId) ?: return null
        val lifetime = accountLifetimes.getOrPut(accountId) { Any() }
        BoundAccount(
            account = account,
            isCurrent = { accountLock.withLock { accountLifetimes[accountId] === lifetime } },
            updateSync = { transform ->
                saveAccount(accountId) { current ->
                    if (accountLifetimes[accountId] === lifetime) current?.let(transform) else null
                }
            },
        )
    }

    override fun tryGetLoadedAccount(accountId: AccountId): LegacyAccount? {
        if (accountLock.isHeldByCurrentThread || !accountLock.tryLock()) return null
        return try {
            if (accountsLoaded) accountCache.findAll().firstOrNull { it.id == accountId } else null
        } finally {
            accountLock.unlock()
        }
    }

    private fun loadAccountsIfNeeded() {
        if (!accountsLoaded) {
            loadAllIntoCache()
            accountsLoaded = true
        }
    }

    override fun moveVisibleAccount(accountId: AccountId, position: Int, displayed: List<AccountId>) = accountLock.withLock {
        super<LegacyAccountManager>.moveVisibleAccount(accountId, position, displayed)
    }

    override fun moveAccount(accountId: AccountId, newPosition: Int) = accountLock.withLock {
        loadAccountsIfNeeded()
        accountDisplayOrderManager.moveToPosition(accountId, newPosition)
        loadAllIntoCache()
    }

    private fun loadAllIntoCache() {
        val accounts = accountStorage.loadAll()
        accountLifetimes.keys.retainAll(accounts.map { it.id }.toSet())
        accountCache.updateAll(accounts)
        val previous = overviewChoices.value
        overviewChoices.value = accounts.associate { it.id to AccountOverviewChoices.bind(it, previous[it.id]) }
    }

    private fun publishOverviewChoices(account: LegacyAccount) {
        val previous = overviewChoices.value
        val choices = AccountOverviewChoices.bind(account, previous[account.id])
        if (choices != previous[account.id]) overviewChoices.value = previous + (account.id to choices)
    }

    override suspend fun create(account: LegacyAccount) = withContext(backgroundDispatcher) {
        createSync(account)
    }

    override fun createSync(account: LegacyAccount) {
        saveAccount(account.id) { existingAccount ->
            require(existingAccount == null) { "Account already exists: ${account.id}" }
            account
        }
    }

    override suspend fun publishImportedAccount(
        account: LegacyAccount,
        pendingFolderSettings: Map<String, String?>,
    ) {
        withContext(backgroundDispatcher + NonCancellable) {
            saveAccount(account.id, pendingFolderSettings) { existingAccount ->
                require(existingAccount == null) { "Imported account already exists" }
                account
            }
        }
    }

    override suspend fun update(
        accountId: AccountId,
        transform: (LegacyAccount) -> LegacyAccount,
    ): LegacyAccount? = withContext(backgroundDispatcher) {
        updateSync(accountId, transform)
    }

    override fun updateSync(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount? {
        return saveAccount(accountId) { currentAccount -> currentAccount?.let(transform) }
    }

    override fun saveOverviewChoiceSync(
        accountId: AccountId,
        field: AccountOverviewChoiceField,
        displayed: AccountOverviewChoice,
        value: String,
    ): Boolean = accountLock.withLock {
        loadAccountsIfNeeded()
        if (overviewChoices.value[accountId]?.get(field) !== displayed) return@withLock false
        val cached = accountCache.findById(accountId) ?: return@withLock false
        // Start from storage so an unrelated committed edit is preserved even after a failed cache refresh.
        val latest = accountStorage.getById(accountId)
        if (latest == null) {
            overviewChoices.value -= accountId
            return@withLock false
        }
        publishOverviewChoices(latest)
        if (overviewChoices.value[accountId]?.get(field) !== displayed) return@withLock false
        val updated = field.update(latest, value)
        if (updated == latest) return@withLock true

        // These two typed fields round-trip unchanged. Once commit returns there is no follow-up
        // operation that could report failure for a value that actually reached disk.
        accountStorage.save(updated)
        publishOverviewChoices(updated)
        // Keep unrelated cache publication and folder-limit follow-up on their existing save path.
        accountCache.update(field.update(cached, value))
        true
    }

    /**
     * Saves the account returned by [createAccount], which receives the cached account (or `null` if there is none).
     *
     * @return The saved account, or `null` if [createAccount] returned `null`.
     */
    private fun saveAccount(
        accountId: AccountId,
        pendingFolderSettings: Map<String, String?> = emptyMap(),
        createAccount: (LegacyAccount?) -> LegacyAccount?,
    ): LegacyAccount? {
        val (savedAccount, isDisplayCountChanged) = accountLock.withLock {
            loadAccountsIfNeeded()
            val previousAccount = accountCache.findById(accountId)
            val previousMailbox = previousAccount?.incomingServerSettings?.captureIncomingMailboxScope()
            val account = createAccount(previousAccount) ?: return null
            require(account.id == accountId) { "Account ID must not change: $accountId -> ${account.id}" }
            // Folders, cached messages, and pending commands are tied to this account's original mailbox.
            if (previousMailbox?.invoke(account.incomingServerSettings) == false) {
                throw ExistingMailboxScopeChangeException()
            }

            val assignedAccount = ensureAssignedAccountNumber(account)
            accountStorage.save(assignedAccount, pendingFolderSettings)
            publishOverviewChoices(assignedAccount)
            // Cache what was stored, not what was passed in, so the in-memory account matches storage
            val storedAccount = checkNotNull(accountStorage.getById(assignedAccount.id)) {
                "Account ${assignedAccount.id} was not found right after saving it"
            }
            publishOverviewChoices(storedAccount)
            accountCache.update(storedAccount)

            storedAccount to (previousAccount != null && previousAccount.displayCount != storedAccount.displayCount)
        }

        // Must run outside accountLock: this opens the message database, whose migrations call findById().
        // Holding the lock here can deadlock with a thread that holds the database lock.
        if (isDisplayCountChanged) {
            resetVisibleLimits(accountId)
        }

        return savedAccount
    }

    private fun resetVisibleLimits(accountId: AccountId) {
        val displayCount = findById(accountId)?.displayCount ?: return
        accountFolderUpdater.resetVisibleLimits(accountId, displayCount)
    }

    fun delete(accountId: AccountId) = accountLock.withLock {
        loadAccountsIfNeeded()
        accountStorage.delete(accountId)
        accountLifetimes.remove(accountId)
        overviewChoices.value -= accountId
        accountCache.delete(accountId)
        ReaderHtmlCache.shared.removeAccount(accountId.toString())
        app.smallthings.email.compat.html.cleaner.RenderedMessageCache.removeAccount(accountId.toString())
    }

    private fun ensureAssignedAccountNumber(account: LegacyAccount): LegacyAccount {
        return if (account.accountNumber != UNASSIGNED_ACCOUNT_NUMBER) {
            account
        } else {
            val newNumber = findNewAccountNumber(accountCache.findAll().map { it.accountNumber })
            account.copy(accountNumber = newNumber)
        }
    }

    private fun findNewAccountNumber(accountNumbers: List<Int>): Int {
        var newAccountNumber = 0
        while (accountNumbers.contains(newAccountNumber)) {
            newAccountNumber++
        }
        return newAccountNumber
    }
}
