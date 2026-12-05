package app.smallthings.email.feature.account.settings.impl.ui.fetchingMail

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isEmpty
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.featureAccountSettingsModule
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateFetchingMailSettings
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@OptIn(ExperimentalCoroutinesApi::class)
internal class AccountPollingViewModelTest {

    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    private fun dummyLegacyAccount(
        accountId: AccountId,
    ): LegacyAccount {
        return LegacyAccount(
            id = accountId,
            name = "Demo",
            email = "demo@example.com",
            displayCount = 500,
            maximumPolledMessageAge = 365,
            maximumAutoDownloadMessageSize = 5242880,
            automaticCheckIntervalMinutes = 720,
            isSyncRemoteDeletions = true,
            isMarkMessageAsReadOnDelete = true,
            deletePolicy = DeletePolicy.MARK_AS_READ,
            expungePolicy = Expunge.EXPUNGE_MANUALLY,
            maxPushFolders = 250,
            idleRefreshMinutes = 48,
            profile = ProfileDto(
                id = accountId,
                name = "Demo",
                color = 0xFF0000,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = AvatarTypeDto.ICON,
                    avatarMonogram = null,
                    avatarImageUri = null,
                    avatarIconName = "star",
                ),
            ),
            identities = listOf(
                Identity(
                    signatureUse = false,
                    description = "Test Identity",
                ),
            ),
            incomingServerSettings = ServerSettings(
                type = "imap",
                host = "imap.example.com",
                port = 993,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "test",
                password = "pass",
                clientCertificateAlias = null,
            ),
            outgoingServerSettings = ServerSettings(
                type = "smtp",
                host = "smtp.example.com",
                port = 465,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "test",
                password = "pass",
                clientCertificateAlias = null,
            ),
        )
    }

    @Test
    fun `account overview resolves its scheduler only after saving and retries a failed resolution`() = runTest {
        val accountId = AccountIdFactory.create()
        var saved = dummyLegacyAccount(accountId)
        var writes = 0
        val resolvedIntervals = mutableListOf<Int>()
        val reconciledIntervals = mutableListOf<Int>()
        val repository = object : LegacyAccountRepository {
            override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = flowOf(saved)
            override suspend fun update(
                accountId: AccountId,
                transform: (LegacyAccount) -> LegacyAccount,
            ): LegacyAccount {
                writes++
                saved = transform(saved)
                return saved
            }
        }
        val dependencies = module {
            single<LegacyAccountRepository> { repository }
            single<Logger> { TestLogger() }
            factory<AccountMailSyncScheduler> {
                resolvedIntervals += saved.automaticCheckIntervalMinutes
                if (writes == 1 && resolvedIntervals.size == 1) error("Synthetic scheduler lookup failure")
                AccountMailSyncScheduler { account -> reconciledIntervals += account.automaticCheckIntervalMinutes }
            }
        }
        val app = koinApplication { modules(featureAccountSettingsModule, dependencies) }
        val model = app.koin.get<AccountPollingViewModel> { parametersOf(accountId) }
        try {
            assertThat(saved.automaticCheckIntervalMinutes).isEqualTo(720)
            model.retry()
            advanceUntilIdle()
            assertThat(resolvedIntervals).isEmpty()
            assertThat(writes).isEqualTo(0)

            model.select(30)
            model.pendingPollFrequency.first { it == 30 }
            assertThat(resolvedIntervals).isEqualTo(listOf(30))
            assertThat(reconciledIntervals).isEmpty()

            model.retry()
            model.pendingPollFrequency.first { it == null }
            assertThat(resolvedIntervals).isEqualTo(listOf(30, 30))
            assertThat(reconciledIntervals).isEqualTo(listOf(30))
            assertThat(writes).isEqualTo(1)
        } finally {
            model.viewModelScope.cancel()
            app.close()
        }
    }

    @Test
    fun `live scheduler uses the sync timestamp updated during its first initialization`() = runTest {
        val reconciled = reconcileAfterSchedulerInitialization { account -> account.updateLastSyncTime(123_456L) }

        assertThat(reconciled.map { it.lastSyncTime }).isEqualTo(listOf(123_456L))
        assertThat(reconciled.single().automaticCheckIntervalMinutes).isEqualTo(30)
    }

    @Test
    fun `live scheduler skips an account deleted during its first initialization`() = runTest {
        val reconciled = reconcileAfterSchedulerInitialization { null }

        assertThat(reconciled).isEmpty()
    }

    private suspend fun reconcileAfterSchedulerInitialization(
        duringInitialization: (LegacyAccount) -> LegacyAccount?,
    ): List<LegacyAccount> {
        val accountId = AccountIdFactory.create()
        val stored = MutableStateFlow<LegacyAccount?>(dummyLegacyAccount(accountId))
        val reconciled = mutableListOf<LegacyAccount>()
        var intervalAtResolution: Int? = null
        val repository = object : LegacyAccountRepository {
            override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = stored
            override suspend fun update(
                accountId: AccountId,
                transform: (LegacyAccount) -> LegacyAccount,
            ): LegacyAccount? = stored.value?.let(transform)?.also { stored.value = it }
        }
        val dependencies = module {
            single<LegacyAccountRepository> { repository }
            factory<AccountMailSyncScheduler> {
                val current = requireNotNull(stored.value)
                intervalAtResolution = current.automaticCheckIntervalMinutes
                stored.value = duringInitialization(current)
                AccountMailSyncScheduler { account -> reconciled += account }
            }
        }
        val app = koinApplication { modules(featureAccountSettingsModule, dependencies) }
        try {
            val update = app.koin.get<AccountSettingsDomainContract.UseCase.UpdateFetchingMailSettings>()
            val result = update(
                accountId,
                AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand.UpdateFolderPollFrequency(30),
            )
            assertThat(result).isEqualTo(Outcome.success(Unit))
            assertThat(intervalAtResolution).isEqualTo(30)
            return reconciled
        } finally {
            app.close()
        }
    }

    @Test
    fun `reopened screen shows the saved frequency and can retry scheduling without saving again`() = runTest {
        val accountId = AccountIdFactory.create()
        var saved = dummyLegacyAccount(accountId)
        var writes = 0
        val scheduledIntervals = mutableListOf<Int>()
        val repository = object : LegacyAccountRepository {
            override fun observeById(accountId: AccountId): Flow<LegacyAccount?> = flowOf(saved)
            override suspend fun update(
                accountId: AccountId,
                transform: (LegacyAccount) -> LegacyAccount,
            ): LegacyAccount {
                writes++
                saved = transform(saved)
                return saved
            }
        }
        val useCase = UpdateFetchingMailSettings(repository, AccountMailSyncScheduler { account ->
            scheduledIntervals += account.automaticCheckIntervalMinutes
            if (scheduledIntervals.size == 1) error("Scheduling failed")
        })
        fun open() = AccountPollingViewModel(accountId, TestLogger(), useCase, useCase)

        val first = open()
        advanceUntilIdle()
        first.select(60)
        advanceUntilIdle()
        assertThat(saved.automaticCheckIntervalMinutes).isEqualTo(60)
        assertThat(first.pendingPollFrequency.value).isEqualTo(60)

        val reopened = open()
        advanceUntilIdle()
        assertThat(saved.automaticCheckIntervalMinutes).isEqualTo(60)
        assertThat(reopened.pendingPollFrequency.value).isEqualTo(60)

        // A different account owner changed the persisted interval before retry.
        saved = saved.copy(automaticCheckIntervalMinutes = 120)
        reopened.retry()
        advanceUntilIdle()
        assertThat(reopened.pendingPollFrequency.value).isEqualTo(null)
        assertThat(saved.automaticCheckIntervalMinutes).isEqualTo(120)
        assertThat(writes).isEqualTo(1)
        assertThat(scheduledIntervals).isEqualTo(listOf(60, 120))
        first.viewModelScope.cancel()
        reopened.viewModelScope.cancel()
    }
}
