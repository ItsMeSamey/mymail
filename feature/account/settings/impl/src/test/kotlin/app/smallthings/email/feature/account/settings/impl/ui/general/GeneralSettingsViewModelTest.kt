package app.smallthings.email.feature.account.settings.impl.ui.general

import app.smallthings.email.core.android.testing.mvi.MviContext
import app.smallthings.email.core.android.testing.mvi.MviTurbines
import app.smallthings.email.core.android.testing.mvi.advanceUntilIdle
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.eygraber.uri.Uri
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.validation.input.IntegerInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import app.smallthings.email.legacy.logging.Log

class GeneralSettingsViewModelTest {

    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
        Log.logger = TestLogger()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `should load account name`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = null,
        )

        generalSettingsRobot(accountId, initialState) {
            verifyAccountNameLoaded()
        }
    }

    @Test
    fun `should load general settings`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )
        val profile = AccountProfile(
            id = accountId,
            name = "John",
            color = 0xFF0000,
            avatar = Avatar.Monogram(
                accountId = accountId,
                value = "J",
            ),
        )

        generalSettingsRobot(accountId, initialState, profile) {
            verifyGeneralSettingsLoaded(profile)
        }
    }

    @Test
    fun `should navigate back when back is pressed`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        generalSettingsRobot(accountId, initialState) {
            pressBack()
            verifyBackNavigation()
        }
    }

    @Test
    fun `should send update command when name changed`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        generalSettingsRobot(accountId, initialState) {
            changeName("New Name")
            verifyLastCommand(UpdateGeneralSettingCommand.UpdateName("New Name"))
        }
    }

    @Test
    fun `should send update command when color changed`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        generalSettingsRobot(accountId, initialState) {
            val newColor = 0x00FF00
            changeColor(newColor)
            verifyLastCommand(UpdateGeneralSettingCommand.UpdateColor(newColor))
        }
    }

    @Test
    fun `should send update command when avatar changed`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        generalSettingsRobot(accountId, initialState) {
            val newAvatar = Avatar.Monogram(
                accountId = accountId,
                value = "A",
            )
            changeAvatar(newAvatar)
            verifyLastCommand(UpdateGeneralSettingCommand.UpdateAvatar(newAvatar))
        }
    }

    @Test
    fun `should emit OpenAvatarImagePicker when select avatar image clicked`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        generalSettingsRobot(accountId, initialState) {
            selectAvatarImage()
            verifyOpenAvatarImagePicker()
        }
    }

    @Test
    fun `should update avatar after image picked successfully`() = runMviTest {
        val accountId = AccountIdFactory.create()
        val initialState = State(
            subtitle = "Subtitle",
        )

        val profile = AccountProfile(
            id = accountId,
            name = "Account",
            color = 0,
            avatar = Avatar.Monogram(accountId = accountId, value = "A"),
        )
        generalSettingsRobot(accountId, initialState, profile) {
            verifyGeneralSettingsLoaded(profile)
            pickAvatarImage(Uri.parse("file:///picked/image.jpg"))
            verifyGeneralSettingsLoaded(profile.copy(avatar = Avatar.Image(accountId, "uri")))
            verifyNoDuplicateProfileWrite()
        }
    }
}

private suspend fun MviContext.generalSettingsRobot(
    accountId: AccountId,
    initialState: State,
    profile: AccountProfile? = null,
    interaction: suspend GeneralSettingsRobot.() -> Unit,
) = GeneralSettingsRobot(this, accountId, initialState, profile).apply {
    initialize()
    interaction()
}

private class GeneralSettingsRobot(
    private val mviContext: MviContext,
    private val accountId: AccountId,
    private val initialState: State = State(),
    private val initialProfile: AccountProfile? = null,
) {
    private lateinit var profileState: MutableStateFlow<AccountProfile?>
    private lateinit var turbines: MviTurbines<State, Effect>
    private var lastCommand: UpdateGeneralSettingCommand? = null

    private val viewModel: GeneralSettingsContract.ViewModel by lazy {
        GeneralSettingsViewModel(
            accountId = accountId,
            getAccountName = {
                flowOf(Outcome.success("Subtitle"))
            },
            getAccountProfile = {
                profileState.map { profile ->
                    profile?.let { Outcome.success(it) }
                        ?: Outcome.failure(
                            AccountSettingError.NotFound(
                                message = "Profile not found",
                            ),
                        )
                }
            },
            updateGeneralSettings = { _, command ->
                lastCommand = command
                Outcome.success(Unit)
            },
            updateAvatarImage = { accountId, _ ->
                val avatar = Avatar.Image(accountId = accountId, uri = "uri")
                profileState.value = profileState.value?.copy(avatar = avatar)
                Outcome.success(avatar)
            },
            logger = TestLogger(),
            initialState = initialState,
        )
    }

    suspend fun initialize() {
        profileState = MutableStateFlow(initialProfile)

        turbines = mviContext.turbinesWithInitialStateCheck(
            initialState = initialState,
            viewModel = viewModel,
        )
    }

    suspend fun verifyAccountNameLoaded() {
        assertThat(turbines.awaitStateItem()).isEqualTo(
            initialState.copy(
                subtitle = "Subtitle",
            ),
        )
    }

    suspend fun verifyGeneralSettingsLoaded(profile: AccountProfile) {
        val expected = initialState.copy(
            name = StringInputField().updateValue(profile.name),
            color = IntegerInputField(value = profile.color),
            avatar = profile.avatar,
        )
        assertThat(turbines.awaitStateItem()).isEqualTo(expected)
    }

    fun pressBack() {
        viewModel.event(GeneralSettingsContract.Event.OnBackPressed)
    }

    suspend fun verifyBackNavigation() {
        assertThat(turbines.awaitEffectItem()).isEqualTo(
            Effect.NavigateBack,
        )
    }

    fun changeName(value: String) {
        viewModel.event(GeneralSettingsContract.Event.OnNameChange(value))
    }

    fun changeColor(value: Int) {
        viewModel.event(GeneralSettingsContract.Event.OnColorChange(value))
    }

    fun changeAvatar(value: Avatar) {
        viewModel.event(GeneralSettingsContract.Event.OnAvatarChange(value))
    }

    fun selectAvatarImage() {
        viewModel.event(GeneralSettingsContract.Event.OnSelectAvatarImageClick)
    }

    fun pickAvatarImage(uri: Uri) {
        viewModel.event(GeneralSettingsContract.Event.OnAvatarImagePicked(uri))
    }

    suspend fun verifyOpenAvatarImagePicker() {
        assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.OpenAvatarImagePicker)
    }

    suspend fun verifyNoDuplicateProfileWrite() {
        mviContext.advanceUntilIdle()
        assertThat(lastCommand).isNull()
    }

    suspend fun verifyLastCommand(expected: UpdateGeneralSettingCommand) {
        mviContext.advanceUntilIdle()
        assertThat(lastCommand).isEqualTo(expected)
    }
}
