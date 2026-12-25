package app.smallthings.email.feature.account.settings.impl.ui.search

import app.cash.turbine.test
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.ui.setting.SettingValue.Select
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.all
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome

internal class SearchSettingBuilderTest {

    private val resources = object : StringsResourceManager {
        override fun stringResource(resourceId: Int): String =
            "string_$resourceId"

        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String =
            "string_$resourceId"
    }

    private val builder = SearchSettingBuilder(resources)

    private fun state(selected: SelectOption = SelectOption("25") { "" }) =
        SearchSettingsContract.State(
            serverSearchLimit = selected,
        )

    @Test
    fun `should build server search limit setting with correct options`() {
        val settings = builder.build(state()) {}

        assertThat(settings).hasSize(1)

        val setting = settings.first()

        assertThat(setting)
            .isInstanceOf<Select>()
            .all {
                prop(Select::id)
                    .isEqualTo(SearchSettingId.SERVER_SEARCH_LIMIT)

                prop(Select::options)
                    .hasSize(ServerSearchLimit.values().size)

                prop(Select::options)
                    .transform { it.map { option -> option.id } }
                    .isEqualTo(
                        listOf("10", "25", "50", "100", "250", "500", "1000", "0"),
                    )
            }
    }

    @Test
    fun `should preserve selected value`() {
        val selected = SelectOption(ServerSearchLimit.HUNDRED.count.toString()) { "" }

        val settings = builder.build(state(selected)) {}

        val select = settings.first() as Select

        assertThat(select.value.id)
            .isEqualTo(ServerSearchLimit.HUNDRED.count.toString())
    }

    @Test
    fun `should contain ALL option`() {
        val settings = builder.build(state()) {}
        val select = settings.first() as Select

        val allOption = select.options.first { it.id == "0" }

        assertThat(allOption.id).isEqualTo("0")
    }

    @Test
    fun `should set correct title from resource`() {
        val settings = builder.build(state()) {}
        val select = settings.first() as Select

        val title = select.title()

        assertThat(title).isEqualTo(
            "string_${R.string.account_settings_remote_search_num_label}",
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSettingsViewModelTest {

    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }
    private fun dummyLegacyAccount(accountId: AccountId) =
        LegacyAccount(
            id = accountId,
            name = "Emon",
            email = "emon@gmail.com",
            profile = ProfileDto(
                id = accountId,
                name = "Emon",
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
            showPictures = ShowPictures.NEVER,
            remoteSearchNumResults = 25,
        )

    private val testResources = object : StringsResourceManager {
        override fun stringResource(resourceId: Int): String =
            "string_$resourceId"

        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String =
            error("Not implemented")
    }

    private fun createViewModel(
        accountId: AccountId = AccountIdFactory.create(),
        getAccountName: AccountSettingsDomainContract.UseCase.GetAccountName,
        getLegacyAccount: AccountSettingsDomainContract.UseCase.GetLegacyAccount,
        updateSearchSettings: AccountSettingsDomainContract.UseCase.UpdateSearchSettings,
    ): SearchSettingsViewModel {
        return SearchSettingsViewModel(
            accountId = accountId,
            getAccountName = getAccountName,
            getLegacyAccount = getLegacyAccount,
            updateSearchSettings = updateSearchSettings,
            logger = TestLogger(),
            resources = testResources,
            dispatcher = mainDispatcher.testDispatcher,
        )
    }

    @Test
    fun `should initialize server search limit from legacy account`() = runTest {
        val vm = createViewModel(
            getAccountName = { flowOf(Outcome.success("My Account")) },
            getLegacyAccount = { Outcome.success(dummyLegacyAccount(it)) },
            updateSearchSettings = { _, _ -> Outcome.success(Unit) },
        )

        advanceUntilIdle()

        assertThat(vm.state.value.serverSearchLimit.id)
            .isEqualTo(ServerSearchLimit.TWENTY_FIVE.count.toString())
    }

    @Test
    fun `should emit navigate back effect when back pressed`() = runTest {
        val vm = createViewModel(
            getAccountName = { flowOf(Outcome.success("My Account")) },
            getLegacyAccount = { Outcome.success(dummyLegacyAccount(it)) },
            updateSearchSettings = { _, _ -> Outcome.success(Unit) },
        )

        vm.effect.test {
            vm.event(SearchSettingsContract.Event.OnBackPressed)

            advanceUntilIdle()

            assertThat(awaitItem())
                .isEqualTo(SearchSettingsContract.Effect.NavigateBack)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `should update server search limit and update state on success`() = runTest {
        var capturedCommand: AccountSettingsDomainContract.UpdateSearchSettingsCommand? = null

        val vm = createViewModel(
            getAccountName = { flowOf(Outcome.success("My Account")) },
            getLegacyAccount = { Outcome.success(dummyLegacyAccount(it)) },
            updateSearchSettings = { _, command ->
                capturedCommand = command
                Outcome.success(Unit)
            },
        )

        val newLimit = ServerSearchLimit.HUNDRED

        vm.event(
            SearchSettingsContract.Event.OnServerSearchLimitChange(
                newLimit.count,
            ),
        )

        advanceUntilIdle()

        assertThat(capturedCommand).isEqualTo(
            AccountSettingsDomainContract.UpdateSearchSettingsCommand
                .UpdateServerSearchLimit(newLimit.count),
        )

        assertThat(vm.state.value.serverSearchLimit.id)
            .isEqualTo(newLimit.count.toString())
    }

    @Test
    fun `should NOT update state when updateSearchSettings fails`() = runTest {
        val vm = createViewModel(
            getAccountName = { flowOf(Outcome.success("My Account")) },
            getLegacyAccount = { Outcome.success(dummyLegacyAccount(it)) },
            updateSearchSettings = { _, _ ->
                Outcome.failure(
                    AccountSettingsDomainContract.AccountSettingError.StorageError("fail"),
                )
            },
        )

        val originalState = vm.state.value.serverSearchLimit.id

        vm.event(
            SearchSettingsContract.Event.OnServerSearchLimitChange(
                ServerSearchLimit.FIFTY.count,
            ),
        )

        advanceUntilIdle()

        assertThat(vm.state.value.serverSearchLimit.id)
            .isEqualTo(originalState)
    }

    @Test
    fun `should update subtitle when account name emits`() = runTest {
        val accountName = "My Account"

        val vm = createViewModel(
            getAccountName = { flowOf(Outcome.success(accountName)) },
            getLegacyAccount = { Outcome.success(dummyLegacyAccount(it)) },
            updateSearchSettings = { _, _ -> Outcome.success(Unit) },
        )

        advanceUntilIdle()

        assertThat(vm.state.value.subtitle)
            .isEqualTo(accountName)
    }
}
