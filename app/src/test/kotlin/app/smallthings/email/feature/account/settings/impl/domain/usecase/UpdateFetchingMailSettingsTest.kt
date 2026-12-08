package app.smallthings.email.feature.account.settings.impl.domain.usecase

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

internal class UpdateFetchingMailSettingsTest {
    private val unusedScheduler = AccountMailSyncScheduler { error("Unexpected mail sync scheduling") }

    private fun createAccount(): LegacyAccount {
        val id = AccountIdFactory.create()

        return LegacyAccount(
            id = id,
            name = "Test Account",
            email = "test@example.com",

            profile = ProfileDto(
                id = id,
                name = "Test Account",
                color = 0xFF0000,
                avatar = AvatarDto(
                    accountId = id,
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
                host = "imap.test.com",
                port = 993,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "user",
                password = "pass",
                clientCertificateAlias = null,
            ),

            outgoingServerSettings = ServerSettings(
                type = "smtp",
                host = "smtp.test.com",
                port = 465,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "user",
                password = "pass",
                clientCertificateAlias = null,
            ),

            displayCount = 10,
            maximumPolledMessageAge = 7,
            maximumAutoDownloadMessageSize = 1024,
            automaticCheckIntervalMinutes = 15,
            isSyncRemoteDeletions = false,
            isMarkMessageAsReadOnDelete = false,
            deletePolicy = DeletePolicy.NEVER,
            expungePolicy = Expunge.EXPUNGE_IMMEDIATELY,
            maxPushFolders = 5,
            idleRefreshMinutes = 15,
        )
    }

    private fun repoWith(account: LegacyAccount) = object : LegacyAccountRepository {
        var updated: LegacyAccount? = null

        override fun observeById(id: AccountId): Flow<LegacyAccount?> = flowOf(updated ?: account)

        override suspend fun update(
            accountId: AccountId,
            transform: (LegacyAccount) -> LegacyAccount,
        ): LegacyAccount? =
            observeById(accountId).firstOrNull()?.let(transform)?.also { updated = it }
    }

    @Test
    fun `should return NotFound when account missing`() = runTest {
        val repo = object : LegacyAccountRepository {
            override fun observeById(id: AccountId): Flow<LegacyAccount?> = emptyFlow()
            override suspend fun update(
                accountId: AccountId,
                transform: (LegacyAccount) -> LegacyAccount,
            ): LegacyAccount? =
                observeById(accountId).firstOrNull()?.let(transform)
        }

        val useCase = UpdateFetchingMailSettings(repo, unusedScheduler)

        val result = useCase(
            AccountIdFactory.create(),
            30,
        )

        assertThat(result).isEqualTo(Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found")))
    }

    @Test
    fun `poll frequency changes reconcile committed work including enabling and disabling`() = runTest {
        val account = createAccount().copy(automaticCheckIntervalMinutes = -1)
        val repo = repoWith(account)
        val appliedIntervals = mutableListOf<Int>()
        val scheduler = AccountMailSyncScheduler { savedAccount ->
            assertThat(savedAccount).isEqualTo(repo.updated)
            appliedIntervals += savedAccount.automaticCheckIntervalMinutes
        }
        val useCase = UpdateFetchingMailSettings(repo, scheduler)

        listOf(30, 60, -1).forEach { interval ->
            val result = useCase(
                account.id,
                interval,
            )
            assertThat(result).isInstanceOf(Outcome.Success::class)
        }

        assertThat(appliedIntervals).isEqualTo(listOf(30, 60, -1))
        assertThat(repo.updated).isEqualTo(account.copy(automaticCheckIntervalMinutes = -1))
    }

    @Test
    fun `a failed scheduling attempt can be retried at the same saved frequency`() = runTest {
        val account = createAccount().copy(automaticCheckIntervalMinutes = -1)
        val repo = repoWith(account)
        var attempts = 0
        val scheduler = AccountMailSyncScheduler { savedAccount ->
            assertThat(savedAccount).isEqualTo(repo.updated)
            attempts++
            if (attempts == 1) error("Work scheduling failed")
        }
        val useCase = UpdateFetchingMailSettings(repo, scheduler)

        assertThat(useCase(account.id, 60)).isInstanceOf(Outcome.Failure::class)
        assertThat(repo.updated?.automaticCheckIntervalMinutes).isEqualTo(60)
        assertThat(useCase.observePendingFrequency(account.id).firstOrNull()).isEqualTo(60)
        assertThat(useCase.retry(account.id)).isEqualTo(Outcome.success(60))
        assertThat(useCase.observePendingFrequency(account.id).firstOrNull()).isEqualTo(null)
        assertThat(attempts).isEqualTo(2)
    }

    @Test
    fun `cancelled scheduling preserves only committed work and retry reads the latest interval`() = runTest {
        var saved = createAccount()
        var cancelWrite = true
        var writes = 0
        val repo = object : LegacyAccountRepository {
            override fun observeById(accountId: AccountId) = flowOf(saved)
            override suspend fun update(accountId: AccountId, transform: (LegacyAccount) -> LegacyAccount): LegacyAccount {
                if (cancelWrite) throw CancellationException("write")
                writes++
                return transform(saved).also { saved = it }
            }
        }
        val attempts = mutableListOf<Int>()
        val useCase = UpdateFetchingMailSettings(repo, AccountMailSyncScheduler {
            attempts += it.automaticCheckIntervalMinutes
            if (attempts.size == 1) throw CancellationException("schedule")
        })
        val pending = useCase.observePendingFrequency(saved.id)
        assertFailsWith<CancellationException> { useCase(saved.id, 30) }
        assertThat(pending.firstOrNull()).isEqualTo(null)
        assertThat(attempts.size).isEqualTo(0)

        cancelWrite = false
        assertFailsWith<CancellationException> { useCase(saved.id, 30) }
        assertThat(saved.automaticCheckIntervalMinutes).isEqualTo(30)
        assertThat(pending.firstOrNull()).isEqualTo(30)
        assertThat(useCase.observePendingFrequency(AccountIdFactory.create()).firstOrNull()).isEqualTo(null)

        saved = saved.copy(automaticCheckIntervalMinutes = 60)
        assertThat(useCase.retry(saved.id)).isEqualTo(Outcome.success(60))
        assertThat(pending.firstOrNull()).isEqualTo(null)
        assertThat(attempts).isEqualTo(listOf(30, 60))
        assertThat(writes).isEqualTo(1)
    }

    @Test
    fun `a failed frequency write does not reconcile mail work`() = runTest {
        val account = createAccount()
        val repo = object : LegacyAccountRepository {
            override fun observeById(id: AccountId): Flow<LegacyAccount?> = flowOf(account)

            override suspend fun update(
                accountId: AccountId,
                transform: (LegacyAccount) -> LegacyAccount,
            ): LegacyAccount? = error("Account write failed")
        }
        var attempts = 0
        val scheduler = AccountMailSyncScheduler { attempts++ }
        val useCase = UpdateFetchingMailSettings(repo, scheduler)

        assertThat(useCase(account.id, 60)).isInstanceOf(Outcome.Failure::class)
        assertThat(attempts).isEqualTo(0)
    }
}
