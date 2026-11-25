package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.State
import app.smallthings.email.legacy.logging.Log
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.legacy.mail.folders.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.assertThatAndEffectTurbineConsumed
import app.smallthings.email.core.android.testing.mvi.assertThatAndStateTurbineConsumed
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class SpecialFoldersViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        try {
            Log.logger
        } catch (_: UninitializedPropertyAccessException) {
            Log.logger = TestLogger()
        }
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `should load folders, validate and save successfully when LoadSpecialFolders event received and setup valid`() =
        runMviTest {
            val accountStateRepository = InMemoryAccountStateRepository()
            val initialState = State(
                isLoading = true,
            )
            val testSubject = createTestSubject(
                formUiModel = FakeSpecialFoldersFormUiModel(),
                validateSpecialFolderOptions = { ValidationSuccess },
                accountStateRepository = accountStateRepository,
                initialState = initialState,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            testSubject.event(Event.LoadSpecialFolderOptions)

            val validatedState = initialState.copy(
                isLoading = false,
                isSuccess = true,
                formState = FormState(
                    archiveSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.archiveSpecialFolderOptions,
                    draftsSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.draftsSpecialFolderOptions,
                    sentSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.sentSpecialFolderOptions,
                    spamSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.spamSpecialFolderOptions,
                    trashSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.trashSpecialFolderOptions,

                    selectedArchiveSpecialFolderOption = SPECIAL_FOLDER_ARCHIVE.copy(isAutomatic = true),
                    selectedDraftsSpecialFolderOption = SPECIAL_FOLDER_DRAFTS.copy(isAutomatic = true),
                    selectedSentSpecialFolderOption = SPECIAL_FOLDER_SENT.copy(isAutomatic = true),
                    selectedSpamSpecialFolderOption = SPECIAL_FOLDER_SPAM.copy(isAutomatic = true),
                    selectedTrashSpecialFolderOption = SPECIAL_FOLDER_TRASH.copy(isAutomatic = true),
                ),
            )

            turbines.assertThatAndStateTurbineConsumed {
                isEqualTo(validatedState)
            }

            turbines.assertThatAndEffectTurbineConsumed {
                isEqualTo(Effect.NavigateNext(false))
            }

            assertThat(accountStateRepository.getState()).isEqualTo(
                AccountState(
                    specialFolderSettings = SpecialFolderSettings(
                        archiveSpecialFolderOption = SPECIAL_FOLDER_ARCHIVE.copy(isAutomatic = true),
                        draftsSpecialFolderOption = SPECIAL_FOLDER_DRAFTS.copy(isAutomatic = true),
                        sentSpecialFolderOption = SPECIAL_FOLDER_SENT.copy(isAutomatic = true),
                        spamSpecialFolderOption = SPECIAL_FOLDER_SPAM.copy(isAutomatic = true),
                        trashSpecialFolderOption = SPECIAL_FOLDER_TRASH.copy(isAutomatic = true),
                    ),
                ),
            )
        }

    @Test
    fun `should load folders and validate unsuccessful when LoadSpecialFolders event received`() = runMviTest {
        val accountStateRepository = InMemoryAccountStateRepository()
        val initialState = State(
            isLoading = true,
        )
        val testSubject = createTestSubject(
            formUiModel = FakeSpecialFoldersFormUiModel(),
            validateSpecialFolderOptions = { Outcome.Failure(TestValidationError) },
            accountStateRepository = accountStateRepository,
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.LoadSpecialFolderOptions)

        val unvalidatedState = initialState.copy(
            isManualSetup = true,
            isLoading = false,
            isSuccess = false,
            formState = FormState(
                archiveSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.archiveSpecialFolderOptions,
                draftsSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.draftsSpecialFolderOptions,
                sentSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.sentSpecialFolderOptions,
                spamSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.spamSpecialFolderOptions,
                trashSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.trashSpecialFolderOptions,

                selectedArchiveSpecialFolderOption = SPECIAL_FOLDER_ARCHIVE.copy(isAutomatic = true),
                selectedDraftsSpecialFolderOption = SPECIAL_FOLDER_DRAFTS.copy(isAutomatic = true),
                selectedSentSpecialFolderOption = SPECIAL_FOLDER_SENT.copy(isAutomatic = true),
                selectedSpamSpecialFolderOption = SPECIAL_FOLDER_SPAM.copy(isAutomatic = true),
                selectedTrashSpecialFolderOption = SPECIAL_FOLDER_TRASH.copy(isAutomatic = true),
            ),
        )

        turbines.assertThatAndStateTurbineConsumed {
            isEqualTo(unvalidatedState)
        }

        turbines.effectTurbine.ensureAllEventsConsumed()

        assertThat(accountStateRepository.getState()).isEqualTo(AccountState())
    }

    @Test
    fun `should change to error state when LoadSpecialFolders fails with loading folder failure`() = runMviTest {
        val initialState = State(
            isLoading = true,
        )
        val testSubject = createTestSubject(
            formUiModel = FakeSpecialFoldersFormUiModel(),
            getSpecialFolderOptions = {
                throw FolderFetcherException(IllegalStateException(), messageFromServer = "Failed to load folders")
            },
            initialState = initialState,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.LoadSpecialFolderOptions)

        turbines.assertThatAndStateTurbineConsumed {
            isEqualTo(
                State(
                    isLoading = false,
                    isSuccess = false,
                    error = SpecialFoldersContract.Failure.LoadFoldersFailed(
                        "Failed to load folders",
                    ),
                ),
            )
        }
    }

    @Test
    fun `should delegate form events to form view model`() = runMviTest {
        val formUiModel = FakeSpecialFoldersFormUiModel()
        val testSubject = createTestSubject(
            formUiModel = formUiModel,
        )

        testSubject.event(FormEvent.ArchiveFolderChanged(SPECIAL_FOLDER_ARCHIVE))
        testSubject.event(FormEvent.DraftsFolderChanged(SPECIAL_FOLDER_DRAFTS))
        testSubject.event(FormEvent.SentFolderChanged(SPECIAL_FOLDER_SENT))
        testSubject.event(FormEvent.SpamFolderChanged(SPECIAL_FOLDER_SPAM))
        testSubject.event(FormEvent.TrashFolderChanged(SPECIAL_FOLDER_TRASH))

        assertThat(formUiModel.events).containsExactly(
            FormEvent.ArchiveFolderChanged(SPECIAL_FOLDER_ARCHIVE),
            FormEvent.DraftsFolderChanged(SPECIAL_FOLDER_DRAFTS),
            FormEvent.SentFolderChanged(SPECIAL_FOLDER_SENT),
            FormEvent.SpamFolderChanged(SPECIAL_FOLDER_SPAM),
            FormEvent.TrashFolderChanged(SPECIAL_FOLDER_TRASH),
        )
    }

    @Test
    fun `should save form data and emit NavigateNext effect when OnNextClicked event received`() = runMviTest {
        val accountStateRepository = InMemoryAccountStateRepository()
        val testSubject = createTestSubject(
            accountStateRepository = accountStateRepository,
            validateSpecialFolderOptions = { Outcome.Failure(TestValidationError) },
            getSpecialFolderOptions = {
                val automatic = listOf(SpecialFolderOption.None(isAutomatic = true))
                SpecialFolderOptions(automatic, automatic, automatic, automatic, automatic)
            },
        )
        testSubject.event(Event.LoadSpecialFolderOptions)
        testScope.advanceUntilIdle()
        val admitted = testSubject.state.value
        assertThat(admitted.isManualSetup).isEqualTo(true)
        assertThat(admitted.isLoading).isEqualTo(false)
        val turbines = turbinesWithInitialStateCheck(testSubject, admitted)

        testSubject.event(Event.OnNextClicked)

        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.NavigateNext(true))
        }

        assertThat(accountStateRepository.getState()).isEqualTo(
            AccountState(
                specialFolderSettings = SpecialFolderSettings(
                    archiveSpecialFolderOption = SpecialFolderOption.None(isAutomatic = true),
                    draftsSpecialFolderOption = SpecialFolderOption.None(isAutomatic = true),
                    sentSpecialFolderOption = SpecialFolderOption.None(isAutomatic = true),
                    spamSpecialFolderOption = SpecialFolderOption.None(isAutomatic = true),
                    trashSpecialFolderOption = SpecialFolderOption.None(isAutomatic = true),
                ),
            ),
        )
    }

    @Test
    fun `should emit NavigateBack effect when OnBackClicked event received`() = runMviTest {
        val testSubject = createTestSubject()
        val turbines = turbinesWithInitialStateCheck(testSubject, State())

        testSubject.event(Event.OnBackClicked)

        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.NavigateBack)
        }
    }

    @Test
    fun `should show form when OnRetryClicked event received`() = runMviTest {
        val initialState = State(error = SpecialFoldersContract.Failure.LoadFoldersFailed("irrelevant"))
        val testSubject = createTestSubject(initialState = initialState)
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        testSubject.event(Event.OnRetryClicked)

        assertThat(turbines.awaitStateItem()).isEqualTo(
            initialState.copy(
                isLoading = true,
                error = null,
            ),
        )

        // Turbine misses the intermediate state because we're using UnconfinedTestDispatcher and StateFlow.
        // Here we need to make sure the coroutine used to load the special folder options has completed.
        mainDispatcher.testDispatcher.scheduler.advanceUntilIdle()

        assertThat(turbines.awaitStateItem()).isEqualTo(
            State(
                isLoading = false,
                isSuccess = true,
                formState = FormState(
                    archiveSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.archiveSpecialFolderOptions,
                    draftsSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.draftsSpecialFolderOptions,
                    sentSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.sentSpecialFolderOptions,
                    spamSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.spamSpecialFolderOptions,
                    trashSpecialFolderOptions = SPECIAL_FOLDER_OPTIONS.trashSpecialFolderOptions,

                    selectedArchiveSpecialFolderOption = SPECIAL_FOLDER_ARCHIVE.copy(isAutomatic = true),
                    selectedDraftsSpecialFolderOption = SPECIAL_FOLDER_DRAFTS.copy(isAutomatic = true),
                    selectedSentSpecialFolderOption = SPECIAL_FOLDER_SENT.copy(isAutomatic = true),
                    selectedSpamSpecialFolderOption = SPECIAL_FOLDER_SPAM.copy(isAutomatic = true),
                    selectedTrashSpecialFolderOption = SPECIAL_FOLDER_TRASH.copy(isAutomatic = true),
                ),
            ),
        )

        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.NavigateNext(false))
        }
    }

    @Test
    fun `superseded folder fetch never publishes old account options`() = runMviTest {
        val replacement = AccountState(emailAddress = "other@example.invalid")
        val repository = InMemoryAccountStateRepository(AccountState(emailAddress = "first@example.invalid"))
        val subject = createTestSubject(
            accountStateRepository = repository,
            getSpecialFolderOptions = {
                repository.setState(replacement)
                SPECIAL_FOLDER_OPTIONS
            },
            validateSpecialFolderOptions = { error("Retired options must not be processed") },
        )
        subject.event(Event.LoadSpecialFolderOptions)
        testScope.advanceUntilIdle()

        assertThat(subject.state.value.formState).isEqualTo(FormState())
        assertThat(subject.state.value.error).isEqualTo(SpecialFoldersContract.Failure.LoadFoldersFailed(null))
        assertThat(repository.getState()).isEqualTo(replacement)
    }

    @Test
    fun `manual next cannot commit previously displayed folders to replacement stage`() = runMviTest {
        val replacement = AccountState(emailAddress = "other@example.invalid")
        val repository = InMemoryAccountStateRepository(AccountState(emailAddress = "first@example.invalid"))
        val subject = createTestSubject(
            accountStateRepository = repository,
            validateSpecialFolderOptions = { Outcome.Failure(TestValidationError) },
        )
        subject.event(Event.LoadSpecialFolderOptions)
        testScope.advanceUntilIdle()
        assertThat(subject.state.value.isManualSetup).isEqualTo(true)

        repository.setState(replacement)
        subject.event(Event.OnNextClicked)

        assertThat(subject.state.value.error).isEqualTo(SpecialFoldersContract.Failure.LoadFoldersFailed(null))
        assertThat(repository.getState()).isEqualTo(replacement)
    }


    @Test
    fun `queued automatic navigation stays bound to the loaded stage`() = runMviTest {
        val replacement = AccountState(emailAddress = "other@example.invalid")
        val repository = InMemoryAccountStateRepository(AccountState(emailAddress = "first@example.invalid"))
        val subject = createTestSubject(accountStateRepository = repository)
        subject.event(Event.LoadSpecialFolderOptions)
        testScope.advanceUntilIdle()
        assertThat(subject.state.value.isSuccess).isEqualTo(true)

        repository.setState(replacement)
        val received = mutableListOf<Effect>()
        testScope.backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            subject.collectEffects { received += it }
        }

        assertThat(received).isEqualTo(emptyList<Effect>())
        assertThat(subject.state.value.error).isEqualTo(SpecialFoldersContract.Failure.LoadFoldersFailed(null))
        assertThat(repository.getState()).isEqualTo(replacement)
    }

    private object TestValidationError : ValidationError

    private companion object {
        fun createTestSubject(
            formUiModel: SpecialFoldersContract.FormUiModel = FakeSpecialFoldersFormUiModel(),
            getSpecialFolderOptions: () -> SpecialFolderOptions = { SPECIAL_FOLDER_OPTIONS },
            validateSpecialFolderOptions: (SpecialFolderOptions) -> ValidationOutcome = { ValidationSuccess },
            accountStateRepository: AccountDomainContract.AccountStateRepository = InMemoryAccountStateRepository(),
            initialState: State = State(),
        ) = SpecialFoldersViewModel(
            formUiModel = formUiModel,
            getSpecialFolderOptions = {
                delay(50)
                getSpecialFolderOptions()
            },
            validateSpecialFolderOptions = validateSpecialFolderOptions,
            accountStateRepository = accountStateRepository,
            initialState = initialState,
        )

        val REMOTE_FOLDER = RemoteFolder(FolderServerId("archive"), "archive", FolderType.ARCHIVE)

        val SPECIAL_FOLDER_ARCHIVE = SpecialFolderOption.Special(
            isAutomatic = false,
            remoteFolder = REMOTE_FOLDER.copy(displayName = "Archive"),
        )
        val SPECIAL_FOLDER_DRAFTS = SpecialFolderOption.Special(
            isAutomatic = false,
            remoteFolder = REMOTE_FOLDER.copy(displayName = "Drafts"),
        )
        val SPECIAL_FOLDER_SENT = SpecialFolderOption.Special(
            isAutomatic = false,
            remoteFolder = REMOTE_FOLDER.copy(displayName = "Sent"),
        )
        val SPECIAL_FOLDER_SPAM = SpecialFolderOption.Special(
            isAutomatic = false,
            remoteFolder = REMOTE_FOLDER.copy(displayName = "Spam"),
        )
        val SPECIAL_FOLDER_TRASH = SpecialFolderOption.Special(
            isAutomatic = false,
            remoteFolder = REMOTE_FOLDER.copy(displayName = "Trash"),
        )

        val SPECIAL_FOLDER_OPTIONS = SpecialFolderOptions(
            archiveSpecialFolderOptions = listOf(
                SPECIAL_FOLDER_ARCHIVE.copy(isAutomatic = true),
                SpecialFolderOption.None(),
                SPECIAL_FOLDER_ARCHIVE,
                SpecialFolderOption.Regular(REMOTE_FOLDER),
            ),
            draftsSpecialFolderOptions = listOf(
                SPECIAL_FOLDER_DRAFTS.copy(isAutomatic = true),
                SpecialFolderOption.None(),
                SPECIAL_FOLDER_DRAFTS,
                SpecialFolderOption.Regular(REMOTE_FOLDER),
            ),
            sentSpecialFolderOptions = listOf(
                SPECIAL_FOLDER_SENT.copy(isAutomatic = true),
                SpecialFolderOption.None(),
                SPECIAL_FOLDER_SENT,
                SpecialFolderOption.Regular(REMOTE_FOLDER),
            ),
            spamSpecialFolderOptions = listOf(
                SPECIAL_FOLDER_SPAM.copy(isAutomatic = true),
                SpecialFolderOption.None(),
                SPECIAL_FOLDER_SPAM,
                SpecialFolderOption.Regular(REMOTE_FOLDER),
            ),
            trashSpecialFolderOptions = listOf(
                SPECIAL_FOLDER_TRASH.copy(isAutomatic = true),
                SpecialFolderOption.None(),
                SPECIAL_FOLDER_TRASH,
                SpecialFolderOption.Regular(REMOTE_FOLDER),
            ),
        )
    }
}
