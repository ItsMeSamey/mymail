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
import kotlinx.coroutines.launch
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
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.featureAccountSettingsModule
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.usecase.UpdateFetchingMailSettings
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.core.common.resources.StringsResourceManager
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@OptIn(ExperimentalCoroutinesApi::class)
internal class FetchingMailSettingsViewModelTest {

    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    private val resources = object : app.smallthings.email.core.common.resources.StringsResourceManager {
        override fun stringResource(resourceId: Int): String = "string_$resourceId"

        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String {
            return stringResource(resourceId)
        }
    }

    private val fetchingMailSettingsOptionsMapper = FetchingMailSettingsOptionsMapper(resources)
    private val idlePollingReconciliation = object : AccountSettingsDomainContract.UseCase.PollingReconciliation {
        override fun observePendingFrequency(accountId: AccountId): Flow<Int?> = flowOf(null)
        override suspend fun retry(
            accountId: AccountId,
        ): Outcome<Int?, AccountSettingsDomainContract.AccountSettingError> = Outcome.success(null)
    }

    private fun defaultState() = FetchingMailSettingsContract.State(
        subtitle = null,
        localFolderSize = SelectOption("10") { "" },
        syncMessageFrom = SelectOption("-1") { "" },
        fetchMessageUpTo = SelectOption("1024") { "" },
        folderPollFrequency = SelectOption("-1") { "" },
        syncServerDeletions = false,
        markAsReadWhenDeleted = false,
        whenIDeleteAMessage = SelectOption(DeletePolicy.NEVER.name) { "" },
        eraseDeletedMessageOnServer = SelectOption(Expunge.EXPUNGE_IMMEDIATELY.name) { "" },
        maxFolderToCheckWithPush = SelectOption("5") { "" },
        refreshIdleConnection = SelectOption("2") { "" },
    )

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

    private fun createViewModel(
        accountId: AccountId,
        initialState: FetchingMailSettingsContract.State = defaultState(),
        getLegacyAccount: suspend (
            AccountId,
        ) -> Outcome<LegacyAccount, AccountSettingsDomainContract.AccountSettingError> = {
            Outcome.success(dummyLegacyAccount(it))
        },
        updateFetchingMailSettings: suspend (
            AccountId,
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand,
        ) -> Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> = { _, _ ->
            Outcome.success(Unit)
        },
        pollingReconciliation: AccountSettingsDomainContract.UseCase.PollingReconciliation = idlePollingReconciliation,
    ) = FetchingMailSettingsViewModel(
        accountId = accountId,
        logger = TestLogger(),
        getAccountName = { flowOf(Outcome.success("Subtitle")) },
        getLegacyAccount = getLegacyAccount,
        updateFetchingMailSettings = updateFetchingMailSettings,
        pollingReconciliation = pollingReconciliation,
        initialState = initialState,
        fetchingMailSettingsOptionsMapper = fetchingMailSettingsOptionsMapper,
    )

    @Test
    fun `live fetching route resolves its scheduler only after saving and retries a failed resolution`() = runTest {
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
            single<StringsResourceManager> { this@FetchingMailSettingsViewModelTest.resources }
            factory<AccountSettingsDomainContract.UseCase.GetAccountName> {
                AccountSettingsDomainContract.UseCase.GetAccountName { flowOf(Outcome.success("Demo")) }
            }
            factory<AccountMailSyncScheduler> {
                resolvedIntervals += saved.automaticCheckIntervalMinutes
                if (writes == 1 && resolvedIntervals.size == 1) error("Synthetic scheduler lookup failure")
                AccountMailSyncScheduler { account -> reconciledIntervals += account.automaticCheckIntervalMinutes }
            }
        }
        val app = koinApplication { modules(featureAccountSettingsModule, dependencies) }
        val model = app.koin.get<FetchingMailSettingsViewModel> { parametersOf(accountId) }
        try {
            model.state.first { it.folderPollFrequency.id == "720" }
            model.event(FetchingMailSettingsContract.Event.OnRetryPollScheduling)
            advanceUntilIdle()
            assertThat(resolvedIntervals).isEmpty()
            assertThat(writes).isEqualTo(0)

            model.event(FetchingMailSettingsContract.Event.OnFolderPollFrequencyChange(SelectOption("30") { "" }))
            model.state.first { it.pendingPollFrequency == 30 }
            assertThat(resolvedIntervals).isEqualTo(listOf(30))
            assertThat(reconciledIntervals).isEmpty()

            model.event(FetchingMailSettingsContract.Event.OnRetryPollScheduling)
            model.state.first { it.pendingPollFrequency == null }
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
        fun open() = createViewModel(
            accountId,
            getLegacyAccount = { Outcome.success(saved) },
            updateFetchingMailSettings = useCase::invoke,
            pollingReconciliation = useCase,
        )

        val first = open()
        advanceUntilIdle()
        first.event(FetchingMailSettingsContract.Event.OnFolderPollFrequencyChange(SelectOption("60") { "" }))
        advanceUntilIdle()
        assertThat(first.state.value.folderPollFrequency.id).isEqualTo("60")
        assertThat(first.state.value.pendingPollFrequency).isEqualTo(60)

        val reopened = open()
        advanceUntilIdle()
        assertThat(reopened.state.value.folderPollFrequency.id).isEqualTo("60")
        assertThat(reopened.state.value.pendingPollFrequency).isEqualTo(60)

        // A different account owner changed the persisted interval before retry.
        saved = saved.copy(automaticCheckIntervalMinutes = 120)
        reopened.event(FetchingMailSettingsContract.Event.OnRetryPollScheduling)
        advanceUntilIdle()
        assertThat(reopened.state.value.pendingPollFrequency).isEqualTo(null)
        assertThat(reopened.state.value.folderPollFrequency.id).isEqualTo("120")
        assertThat(writes).isEqualTo(1)
        assertThat(scheduledIntervals).isEqualTo(listOf(60, 120))
    }

    @Test
    fun `should navigate back when back pressed`() = runTest {
        val vm = createViewModel(AccountIdFactory.create())

        val effects = mutableListOf<FetchingMailSettingsContract.Effect>()

        val job = launch {
            vm.effect.collect {
                effects.add(it)
            }
        }

        vm.event(FetchingMailSettingsContract.Event.OnBackPressed)

        advanceUntilIdle()

        assertThat(effects.first())
            .isEqualTo(FetchingMailSettingsContract.Effect.NavigateBack)

        job.cancel()
    }

    @Test
    fun `should navigate to incoming server settings`() = runTest {
        val vm = createViewModel(AccountIdFactory.create())

        val effects = mutableListOf<FetchingMailSettingsContract.Effect>()

        val job = launch {
            vm.effect.collect {
                effects.add(it)
            }
        }

        vm.event(FetchingMailSettingsContract.Event.OnInComingServerClick)

        advanceUntilIdle()

        assertThat(effects.first())
            .isEqualTo(
                FetchingMailSettingsContract.Effect.NavigateToIncomingServerSettings,
            )

        job.cancel()
    }

    @Test
    fun `should navigate to advanced fetching mail settings`() = runTest {
        val vm = createViewModel(AccountIdFactory.create())

        val effects = mutableListOf<FetchingMailSettingsContract.Effect>()

        val job = launch {
            vm.effect.collect {
                effects.add(it)
            }
        }

        advanceUntilIdle()
        vm.event(FetchingMailSettingsContract.Event.OnAdvanceClick)

        advanceUntilIdle()

        assertThat(effects.first())
            .isEqualTo(
                FetchingMailSettingsContract.Effect.NavigateToAdvancedFetchingMailSettings,
            )

        job.cancel()
    }

    @Test
    fun `POP3 does not open push settings or persist a push change`() = runTest {
        val accountId = AccountIdFactory.create()
        val account = dummyLegacyAccount(accountId)
        val vm = createViewModel(
            accountId,
            getLegacyAccount = {
                Outcome.success(account.copy(incomingServerSettings = account.incomingServerSettings.copy(type = "pop3")))
            },
            updateFetchingMailSettings = { _, _ -> error("Unsupported push controls must not save") },
        )
        val effects = mutableListOf<FetchingMailSettingsContract.Effect>()
        val collector = launch { vm.effect.collect { effects += it } }

        advanceUntilIdle()
        vm.event(FetchingMailSettingsContract.Event.OnAdvanceClick)
        vm.event(FetchingMailSettingsContract.Event.OnMaxFolderToCheckWithPushChange(SelectOption("100") { "100" }))
        vm.event(FetchingMailSettingsContract.Event.OnRefreshIdleConnectionFrequencyChange(SelectOption("24") { "24" }))
        advanceUntilIdle()

        assertThat(vm.state.value.supportsPush).isEqualTo(false)
        assertThat(effects).isEmpty()
        collector.cancel()
    }

    @Test
    fun `should initialize state from legacy account`() = runTest {
        val accountId = AccountIdFactory.create()

        val vm = createViewModel(accountId)

        advanceUntilIdle()

        with(vm.state.value) {
            assertThat(localFolderSize.id).isEqualTo("500")
            assertThat(syncMessageFrom.id).isEqualTo("365")
            assertThat(fetchMessageUpTo.id).isEqualTo("5242880")
            assertThat(folderPollFrequency.id).isEqualTo("720")
            assertThat(syncServerDeletions).isEqualTo(true)
            assertThat(markAsReadWhenDeleted).isEqualTo(true)
            assertThat(whenIDeleteAMessage.id)
                .isEqualTo(DeletePolicy.MARK_AS_READ.name)

            assertThat(eraseDeletedMessageOnServer.id)
                .isEqualTo(Expunge.EXPUNGE_MANUALLY.name)

            assertThat(maxFolderToCheckWithPush.id).isEqualTo("250")
            assertThat(refreshIdleConnection.id).isEqualTo("48")
        }
    }

    @Test
    fun `should update subtitle when account name is loaded`() = runTest {
        val accountId = AccountIdFactory.create()

        val vm = FetchingMailSettingsViewModel(
            accountId = accountId,
            logger = TestLogger(),
            getAccountName = {
                flowOf(Outcome.success("My Account"))
            },
            getLegacyAccount = {
                Outcome.success(dummyLegacyAccount(accountId))
            },
            updateFetchingMailSettings = { _, _ ->
                Outcome.success(Unit)
            },
            initialState = defaultState(),
            pollingReconciliation = idlePollingReconciliation,
            fetchingMailSettingsOptionsMapper = fetchingMailSettingsOptionsMapper,
        )

        advanceUntilIdle()

        assertThat(vm.state.value.subtitle)
            .isEqualTo("My Account")
    }

    @Test
    fun `should update local folder size`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("1000") { "1000" }

        vm.event(
            FetchingMailSettingsContract.Event.OnLocalFolderSizeChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateLocalFolderSize(1000),
        )

        assertThat(vm.state.value.localFolderSize.id)
            .isEqualTo("1000")
    }

    @Test
    fun `should update sync message from`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("28") { "28" }

        vm.event(
            FetchingMailSettingsContract.Event.OnSyncMessageFromChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateSyncMessageFrom(28),
        )

        assertThat(vm.state.value.syncMessageFrom.id)
            .isEqualTo("28")
    }

    @Test
    fun `should update fetch message up to`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("2097152") { "2097152" }

        vm.event(
            FetchingMailSettingsContract.Event.OnFetchMessageUpToChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateFetchMessageUpTo(2097152),
        )

        assertThat(vm.state.value.fetchMessageUpTo.id)
            .isEqualTo("2097152")
    }

    @Test
    fun `should update folder poll frequency`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("360") { "360" }

        vm.event(
            FetchingMailSettingsContract.Event.OnFolderPollFrequencyChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateFolderPollFrequency(360),
        )

        assertThat(vm.state.value.folderPollFrequency.id)
            .isEqualTo("360")
    }

    @Test
    fun `should update sync server deletions`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        vm.event(
            FetchingMailSettingsContract.Event.OnSyncServerDeletionsToggle(true),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateSyncServerDeletions(true),
        )

        assertThat(vm.state.value.syncServerDeletions)
            .isEqualTo(true)
    }

    @Test
    fun `should update mark as read when deleted`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        vm.event(
            FetchingMailSettingsContract.Event.OnMarkAsReadWhenDeletedToggle(true),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateMarkAsReadWhenDeleted(true),
        )

        assertThat(vm.state.value.markAsReadWhenDeleted)
            .isEqualTo(true)
    }

    @Test
    fun `should update delete policy`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption(DeletePolicy.ON_DELETE.name) { "" }

        vm.event(
            FetchingMailSettingsContract.Event.OnWhenIDeleteAMessageChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateDeletePolicy(DeletePolicy.ON_DELETE.name),
        )

        assertThat(vm.state.value.whenIDeleteAMessage.id)
            .isEqualTo(DeletePolicy.ON_DELETE.name)
    }

    @Test
    fun `should update expunge policy`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption(Expunge.EXPUNGE_ON_POLL.name) { "" }

        vm.event(
            FetchingMailSettingsContract.Event
                .OnEraseDeletedMessageOnServerChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateExpungePolicy(
                    Expunge.EXPUNGE_ON_POLL.name,
                ),
        )

        assertThat(vm.state.value.eraseDeletedMessageOnServer.id)
            .isEqualTo(Expunge.EXPUNGE_ON_POLL.name)
    }

    @Test
    fun `should update max folder to check with push`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("100") { "" }

        advanceUntilIdle()
        vm.event(
            FetchingMailSettingsContract.Event
                .OnMaxFolderToCheckWithPushChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateMaxPushFolders(100),
        )

        assertThat(vm.state.value.maxFolderToCheckWithPush.id)
            .isEqualTo("100")
    }

    @Test
    fun `should update refresh idle connection frequency`() = runTest {
        val accountId = AccountIdFactory.create()

        var command:
            AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand? = null

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, updateCommand ->
                command = updateCommand
                Outcome.success(Unit)
            },
        )

        val option = SelectOption("24") { "" }

        advanceUntilIdle()
        vm.event(
            FetchingMailSettingsContract.Event
                .OnRefreshIdleConnectionFrequencyChange(option),
        )

        advanceUntilIdle()

        assertThat(command).isEqualTo(
            AccountSettingsDomainContract
                .UpdateFetchingMailSettingsCommand
                .UpdateIdleRefreshMinutes(24),
        )

        assertThat(vm.state.value.refreshIdleConnection.id)
            .isEqualTo("24")
    }

    @Test
    fun `should keep default state when loading settings fails`() = runTest {
        val accountId = AccountIdFactory.create()

        val vm = createViewModel(
            accountId = accountId,
            getLegacyAccount = {
                Outcome.failure(
                    AccountSettingsDomainContract.AccountSettingError.StorageError(
                        "error",
                    ),
                )
            },
        )

        advanceUntilIdle()

        assertThat(vm.state.value.localFolderSize.id)
            .isEqualTo("10")

        assertThat(vm.state.value.syncServerDeletions)
            .isEqualTo(false)
    }

    @Test
    fun `should not update local folder size when update fails`() = runTest {
        val accountId = AccountIdFactory.create()

        val vm = createViewModel(
            accountId = accountId,
            updateFetchingMailSettings = { _, _ ->
                Outcome.failure(
                    AccountSettingsDomainContract.AccountSettingError.StorageError(
                        "error",
                    ),
                )
            },
        )

        vm.event(
            FetchingMailSettingsContract.Event.OnLocalFolderSizeChange(
                SelectOption("1000") { "" },
            ),
        )

        advanceUntilIdle()

        assertThat(vm.state.value.localFolderSize.id)
            .isEqualTo("500")
    }
}
