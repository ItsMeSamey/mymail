package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.collections.emptyMap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.core.android.testing.mvi.advanceUntilIdle
import app.smallthings.email.core.android.testing.mvi.assertThatAndEffectTurbineConsumed
import app.smallthings.email.core.android.testing.mvi.runMviTest
import app.smallthings.email.core.android.testing.mvi.turbinesWithInitialStateCheck
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayAccount
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayAccount
import app.smallthings.email.feature.mail.folder.display.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayAccount
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Effect
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Event
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.FakeData.MAIL_DISPLAY_ACCOUNT

@OptIn(ExperimentalCoroutinesApi::class)
internal class DrawerViewModelTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mainDispatcher = MainDispatcherHelper(UnconfinedTestDispatcher())

    @BeforeTest
    fun setUp() {
        mainDispatcher.setUp()
    }

    @AfterTest
    fun tearDown() {
        mainDispatcher.tearDown()
    }

    @Test
    fun `should collect display accounts when created and select first as selected`() = runTest {
        val displayAccounts = createDisplayAccountList(2)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value.accounts.size).isEqualTo(displayAccounts.size)
        assertThat(testSubject.state.value.accounts).isEqualTo(displayAccounts)
        assertThat(testSubject.state.value.selectedAccountId).isEqualTo(displayAccounts.first().id)
    }

    @Test
    fun `should reselect selected account when old not present anymore`() = runTest {
        val displayAccounts = createDisplayAccountList(3)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )

        advanceUntilIdle()

        val newDisplayAccounts = displayAccounts.drop(1)
        getDisplayAccountsFlow.emit(newDisplayAccounts)

        advanceUntilIdle()

        assertThat(testSubject.state.value.accounts.size).isEqualTo(newDisplayAccounts.size)
        assertThat(testSubject.state.value.accounts).isEqualTo(newDisplayAccounts)
        assertThat(testSubject.state.value.selectedAccountId).isEqualTo(newDisplayAccounts.first().id)
    }

    @Test
    fun `should set selected account to null when no accounts are present`() = runTest {
        val getDisplayAccountsFlow = MutableStateFlow(emptyList<MailDisplayAccount>())
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )

        advanceUntilIdle()

        assertThat(testSubject.state.value.accounts.size).isEqualTo(0)
        assertThat(testSubject.state.value.selectedAccountId).isEqualTo(null)
    }

    @Test
    fun `should send OpenAccount effect when OnAccountClick event is received`() = runMviTest {
        val displayAccounts = createDisplayAccountList(3)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )
        val turbines = turbinesWithInitialStateCheck(
            testSubject,
            State(
                accounts = displayAccounts.toImmutableList(),
                selectedAccountId = displayAccounts.first().id,
            ),
        )

        advanceUntilIdle()

        testSubject.event(Event.OnAccountClick(displayAccounts[1]))

        advanceUntilIdle()

        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.OpenAccount(displayAccounts[1].id))
        }
    }

    @Test
    fun `should emit CloseDrawer effect after emitting OpenAccount if AutoExpandFolder is Set`() = runMviTest {
        val displayAccounts = createDisplayAccountList(1) + createDisplayAccount(
            id = AccountIdFactory.create(),
            hasAutoExpandFolder = true,
        )
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )
        val turbines = turbinesWithInitialStateCheck(
            testSubject,
            State(
                accounts = displayAccounts.toImmutableList(),
                selectedAccountId = displayAccounts.first().id,
            ),
        )
        advanceUntilIdle()

        testSubject.event(Event.OnAccountClick(displayAccounts[1]))

        assertThat(turbines.awaitEffectItem()).isEqualTo(
            Effect.OpenAccount(displayAccounts[1].id),
        )
        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.CloseDrawer)
        }
    }

    @Test
    fun `should not emit CloseDrawer effect after emitting OpenAccount if AutoExpandFolder is None`() = runMviTest {
        val displayAccounts = createDisplayAccountList(1) + createDisplayAccount(
            id = AccountIdFactory.create(),
            hasAutoExpandFolder = false,
        )
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
        )
        val turbines = turbinesWithInitialStateCheck(
            testSubject,
            State(
                accounts = displayAccounts.toImmutableList(),
                selectedAccountId = displayAccounts.first().id,
            ),
        )
        advanceUntilIdle()

        testSubject.event(Event.OnAccountClick(displayAccounts[1]))

        assertThat(turbines.awaitEffectItem()).isEqualTo(
            Effect.OpenAccount(displayAccounts[1].id),
        )

        advanceUntilIdle()
        turbines.effectTurbine.expectNoEvents()
    }

    @Test
    fun `should collect display folders for selected account`() = runTest {
        val displayAccounts = createDisplayAccountList(3)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val displayFoldersMap = mapOf(
            displayAccounts[0].id to createDisplayFolderList(3),
        )
        val displayFoldersFlow = MutableStateFlow(displayFoldersMap)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
            displayFoldersFlow = displayFoldersFlow,
        )

        advanceUntilIdle()

        val displayFolders = displayFoldersMap[displayAccounts[0].id] ?: emptyList()
        assertThat(testSubject.state.value.folders.size).isEqualTo(displayFolders.size)
        assertThat(testSubject.state.value.folders).isEqualTo(displayFolders)
    }

    @Test
    fun `should collect display folders when selected account is changed`() = runTest {
        val displayAccounts = createDisplayAccountList(3)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val displayFoldersMap = mapOf(
            displayAccounts[0].id to createDisplayFolderList(1),
            displayAccounts[1].id to createDisplayFolderList(5),
            displayAccounts[2].id to createDisplayFolderList(10),
        )
        val displayFoldersFlow = MutableStateFlow(displayFoldersMap)
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
            displayFoldersFlow = displayFoldersFlow,
        )

        advanceUntilIdle()

        testSubject.event(Event.SelectAccount(displayAccounts[1].id))

        advanceUntilIdle()

        val displayFolders = displayFoldersMap[displayAccounts[1].id] ?: emptyList()
        assertThat(testSubject.state.value.folders.size).isEqualTo(displayFolders.size)
        assertThat(testSubject.state.value.folders).isEqualTo(displayFolders)
    }

    @Test
    fun `late folder updates from the old account cannot replace the new selection`() = runTest {
        val (first, second) = createDisplayAccountList(2)
        val oldRow = createDisplayFolder(first.id, 9, "Clients/Work")
        val newRow = createDisplayFolder(second.id, 9, "Clients/Work")
        val folders = MutableStateFlow(mapOf(first.id to listOf(oldRow)))
        val subject = createTestSubject(displayAccountsFlow = flowOf(listOf(first, second)), displayFoldersFlow = folders)
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolder).isEqualTo(oldRow)

        subject.event(Event.SelectAccount(second.id))
        folders.value = mapOf(first.id to listOf(oldRow.copy(unreadMessageCount = 1)))
        advanceUntilIdle()
        assertThat(subject.state.value.folders).isEqualTo(emptyList())
        subject.event(Event.OnFolderClick(oldRow))
        folders.value = mapOf(second.id to listOf(newRow))
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolder).isEqualTo(newRow)
        assertThat(subject.state.value.folders).isEqualTo(listOf(newRow))
    }

    @Test
    fun `requested folder survives an empty first snapshot and clears when its mailbox is removed`() = runTest {
        val account = createDisplayAccount()
        val inbox = createDisplayFolder(account.id, 1, "Inbox")
        val requested = createDisplayFolder(account.id, 2, "Projects/Work")
        val folders = MutableStateFlow<Map<AccountId, List<DisplayFolder>>>(emptyMap())
        val subject = createTestSubject(displayAccountsFlow = flowOf(listOf(account)), displayFoldersFlow = folders)
        subject.event(Event.SelectFolder(requested.folderId))
        folders.value = mapOf(account.id to emptyList())
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolderId).isEqualTo(requested.folderId)
        assertThat(subject.state.value.selectedFolder).isEqualTo(null)

        folders.value = mapOf(account.id to listOf(inbox, requested))
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolder).isEqualTo(requested)
        folders.value = emptyMap()
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolderId).isEqualTo(null)
    }

    @Test
    fun `nested folder names keep real identities across updates without selectable virtual parents`() = runTest {
        val account = createDisplayAccount()
        val first = createDisplayFolder(account.id, 41, "Customers/Work")
        val second = createDisplayFolder(account.id, 42, "Suppliers/Work")
        val folders = MutableStateFlow(mapOf(account.id to listOf(first, second)))
        val subject = createTestSubject(displayAccountsFlow = flowOf(listOf(account)), displayFoldersFlow = folders)
        advanceUntilIdle()
        subject.event(Event.SelectFolder(second.folderId))
        val refreshed = second.copy(unreadMessageCount = 11)
        folders.value = mapOf(account.id to listOf(refreshed, first))
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolder).isEqualTo(refreshed)
        assertThat(subject.state.value.folders.map { it.folderId }).isEqualTo(listOf(second.folderId, first.folderId))

        subject.event(Event.SelectFolder("placeholder:${account.id}:Customers"))
        assertThat(subject.state.value.selectedFolder).isEqualTo(null)
        folders.value = mapOf(account.id to listOf(first, refreshed))
        advanceUntilIdle()
        assertThat(subject.state.value.selectedFolder).isEqualTo(first)
    }

    @Test
    fun `deselection clears visible folders and stops previous account emissions`() = runTest {
        val account = createDisplayAccount()
        val folders = MutableStateFlow(mapOf(account.id to createDisplayFolderList(3)))
        val testSubject = createTestSubject(
            displayAccountsFlow = MutableStateFlow(listOf(account)),
            displayFoldersFlow = folders,
        )
        advanceUntilIdle()
        assertThat(testSubject.state.value.folders.size).isEqualTo(3)

        testSubject.event(Event.SelectAccount(null))
        assertThat(testSubject.state.value.folders.size).isEqualTo(0)
        assertThat(testSubject.state.value.selectedFolder).isEqualTo(null)

        folders.value = mapOf(account.id to createDisplayFolderList(4))
        advanceUntilIdle()
        assertThat(testSubject.state.value.folders.size).isEqualTo(0)
    }

    @Test
    fun `should emit OpenFolder effect when OnFolderClick event is received`() = runMviTest {
        val displayAccounts = createDisplayAccountList(3)
        val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
        val displayFoldersMap = mapOf(
            displayAccounts[0].id to createDisplayFolderList(3),
        )
        val displayFoldersFlow = MutableStateFlow(displayFoldersMap)
        val initialState = State(
            accounts = displayAccounts.toImmutableList(),
            selectedAccountId = displayAccounts[0].id,
            folders = displayFoldersMap[displayAccounts[0].id]!!.toImmutableList(),
            selectedFolderId = displayFoldersMap[displayAccounts[0].id]!![0].folderId,
            selectedFolder = displayFoldersMap[displayAccounts[0].id]!![0],
        )
        val testSubject = createTestSubject(
            displayAccountsFlow = getDisplayAccountsFlow,
            displayFoldersFlow = displayFoldersFlow,
        )
        val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

        advanceUntilIdle()

        val displayFolders = displayFoldersMap[displayAccounts[0].id] ?: emptyList()
        testSubject.event(Event.OnFolderClick(displayFolders[1]))

        // Consume the state update
        turbines.awaitStateItem()

        assertThat(turbines.awaitEffectItem()).isEqualTo(
            Effect.OpenFolder(
                accountId = requireNotNull(displayFolders[1].accountId),
                folderId = displayFolders[1].folder.id,
            ),
        )

        turbines.assertThatAndEffectTurbineConsumed {
            isEqualTo(Effect.CloseDrawer)
        }
    }

    @Test
    fun `should emit OpenUnifiedFolder when OnFolderClick event for unified folder is received`() =
        runMviTest {
            val displayAccounts = createDisplayAccountList(1)
            val getDisplayAccountsFlow = MutableStateFlow(displayAccounts)
            val displayFoldersMap = mapOf(
                displayAccounts[0].id to
                    createDisplayFolderList(1) + listOf(
                        createDisplayUnifiedFolder(role = FolderRole.SENT),
                    ),
            )
            val displayFoldersFlow = MutableStateFlow(displayFoldersMap)
            val initialState = State(
                accounts = displayAccounts.toImmutableList(),
                selectedAccountId = displayAccounts[0].id,
                folders = displayFoldersMap[displayAccounts[0].id]!!.toImmutableList(),
                selectedFolderId = displayFoldersMap[displayAccounts[0].id]!![0].folderId,
                selectedFolder = displayFoldersMap[displayAccounts[0].id]!![0],
            )
            val testSubject = createTestSubject(
                displayAccountsFlow = getDisplayAccountsFlow,
                displayFoldersFlow = displayFoldersFlow,
            )
            val turbines = turbinesWithInitialStateCheck(testSubject, initialState)

            advanceUntilIdle()

            val displayFolders = displayFoldersMap[displayAccounts[0].id] ?: emptyList()
            testSubject.event(Event.OnFolderClick(displayFolders[1]))

            // Consume the state update
            turbines.awaitStateItem()

            assertThat(turbines.awaitEffectItem()).isEqualTo(Effect.OpenUnifiedFolder(FolderRole.SENT))

            turbines.assertThatAndEffectTurbineConsumed {
                isEqualTo(Effect.CloseDrawer)
            }
        }

    @Test
    fun `manage folders opens the selected mailbox and ignores a stale row`() = runMviTest {
        val initial = State(accounts = listOf(MAIL_DISPLAY_ACCOUNT).toImmutableList(), selectedAccountId = MAIL_DISPLAY_ACCOUNT.id)
        val subject = createTestSubject(initialState = initial, displayAccountsFlow = flow { emit(listOf(MAIL_DISPLAY_ACCOUNT)) })
        val turbines = turbinesWithInitialStateCheck(subject, initial)
        subject.event(Event.OnManageFoldersClick(AccountIdFactory.create()))
        turbines.effectTurbine.expectNoEvents()
        subject.event(Event.OnManageFoldersClick(MAIL_DISPLAY_ACCOUNT.id))
        turbines.assertThatAndEffectTurbineConsumed { isEqualTo(Effect.OpenManageFolders(MAIL_DISPLAY_ACCOUNT.id)) }
    }

    @Test
    fun `unified management opens only a current real account from the current scope`() = runMviTest {
        val unified = UnifiedDisplayAccount(0, 0, false)
        val first = createDisplayAccount()
        val second = createDisplayAccount()
        val accounts = persistentListOf(unified, first, second)
        val initial = State(accounts = accounts, selectedAccountId = unified.id)
        val subject = createTestSubject(initialState = initial, displayAccountsFlow = flowOf(accounts))
        val turbines = turbinesWithInitialStateCheck(subject, initial)
        assertThat(initial.manageableAccounts()).isEqualTo(listOf(first, second))

        subject.event(Event.OnManageFoldersClick(unified.id, unified.id))
        subject.event(Event.OnManageFoldersClick(AccountIdFactory.create(), unified.id))
        turbines.effectTurbine.expectNoEvents()
        subject.event(Event.OnManageFoldersClick(second.id, unified.id))
        turbines.assertThatAndEffectTurbineConsumed { isEqualTo(Effect.OpenManageFolders(second.id)) }

        subject.event(Event.SelectAccount(first.id))
        turbines.awaitStateItem()
        subject.event(Event.OnManageFoldersClick(second.id, unified.id))
        turbines.effectTurbine.expectNoEvents()
        assertThat(subject.state.value.manageableAccounts()).isEqualTo(listOf(first))
    }

    @Test
    fun `open folder menu retains folder rows and manage submenu across count changes`() {
        val account = createDisplayAccount()
        val unified = UnifiedDisplayAccount(0, 0, false)
        val folder = createDisplayUnifiedFolder(FolderRole.INBOX)
        val state = State(
            accounts = persistentListOf(unified, account),
            selectedAccountId = unified.id,
            folders = persistentListOf(folder),
        )
        val refreshed = state.copy(
            accounts = persistentListOf(unified.copy(unreadMessageCount = 7), account.copy(starredMessageCount = 2)),
            folders = persistentListOf(folder.copy(unreadMessageCount = 7, starredMessageCount = 2)),
        )
        assertThat(state.hasSameFolderMenuTargets(refreshed)).isEqualTo(true)
        assertThat(state.hasSameFolderMenuTargets(refreshed.copy(selectedFolderId = folder.folderId))).isEqualTo(false)
        assertThat(state.hasSameFolderMenuTargets(refreshed.copy(selectedAccountId = account.id))).isEqualTo(false)
        assertThat(state.hasSameFolderMenuTargets(refreshed.copy(folders = persistentListOf()))).isEqualTo(false)
        assertThat(state.hasSameFolderMenuTargets(refreshed.copy(accounts = persistentListOf(unified)))).isEqualTo(false)
    }

    private fun createTestSubject(
        initialState: State = State(),
        displayAccountsFlow: Flow<List<DisplayAccount>> = flow { emit(emptyList()) },
        displayFoldersFlow: Flow<Map<AccountId, List<DisplayFolder>>> = flow { emit(emptyMap()) },
    ): DrawerViewModel {
        return DrawerViewModel(
            initialState = initialState,
            getDisplayAccounts = { displayAccountsFlow },
            getDisplayFoldersForAccount = { accountId ->
                displayFoldersFlow.map { it[accountId] ?: emptyList() }
            },
        )
    }

    private fun createDisplayAccount(
        id: AccountId = AccountIdFactory.create(),
        name: String = "name",
        email: String = "test@example.com",
        unreadCount: Int = 0,
        starredCount: Int = 0,
        hasAutoExpandFolder: Boolean = false,
    ): MailDisplayAccount {
        return MailDisplayAccount(
            id = id,
            name = name,
            email = email,
            color = 0,
            unreadMessageCount = unreadCount,
            starredMessageCount = starredCount,
            hasError = false,
            hasAutoExpandFolder = hasAutoExpandFolder,
        )
    }

    private fun createDisplayAccountList(count: Int): List<MailDisplayAccount> {
        return List(count) {
            createDisplayAccount(
                id = AccountIdFactory.create(),
            )
        }
    }

    private fun createDisplayFolder(
        accountId: AccountId = AccountIdFactory.create(),
        id: Long = 1234,
        name: String = "name",
        type: FolderType = FolderType.REGULAR,
        unreadCount: Int = 0,
        starredCount: Int = 0,
    ): MailDisplayFolder {
        val folder = Folder(
            id = id,
            name = name,
            type = type,
            isLocalOnly = false,
        )

        return MailDisplayFolder(
            accountId = accountId,
            folder = folder,
            unreadMessageCount = unreadCount,
            starredMessageCount = starredCount,
        )
    }

    private fun createDisplayFolderList(count: Int): List<MailDisplayFolder> {
        return List(count) { index ->
            createDisplayFolder(
                id = index.toLong() + 100,
            )
        }
    }

    private fun createDisplayUnifiedFolder(
        role: FolderRole = FolderRole.INBOX,
        unreadCount: Int = 0,
        starredCount: Int = 0,
    ): UnifiedDisplayFolder {
        return UnifiedDisplayFolder(
            role = role,
            unreadMessageCount = unreadCount,
            starredMessageCount = starredCount,
        )
    }
}
