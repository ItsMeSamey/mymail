package app.smallthings.email.legacy.ui.managefolders

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.FolderCatalogStatus
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mailstore.specialFolderAssignment
import app.smallthings.email.legacy.ui.settings.account.FolderRole
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

class ManageFoldersFragment : AccountSettingsFragment() {
    private val viewModel: ManageFoldersViewModel by viewModel()
    private val folderNameFormatter: FolderNameFormatter by inject()
    private val messagingController: MessagingController by inject()
    private val folderIconProvider: FolderIconProvider by inject { parametersOf(requireActivity().theme) }

    private lateinit var accountId: AccountId
    private val folders by lazy { viewModel.getFolders(accountId) }
    private val folderListAdapter = FolderListAdapter { folder -> openFolderSettings(folder.folderId) }
    private var physicalFolders: List<MailDisplayFolder>? = null
    private var assignedRoles = emptyMap<Long, List<FolderRole>>()
    private var assignedTypes: Map<Long, FolderType>? = null
    private var folderItems: List<FolderListItem>? = null
    private var folderQuery = ""
    private var searchExpanded = false
    private var searchMenuItem: MenuItem? = null
    private val searchBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            searchMenuItem?.collapseActionView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val arguments = arguments ?: error("Missing arguments")
        val accountIdRaw = arguments.getString(EXTRA_ACCOUNT) ?: error("Missing argument '$EXTRA_ACCOUNT'")
        accountId = AccountIdFactory.of(accountIdRaw)
        folderQuery = savedInstanceState?.getString(STATE_FOLDER_QUERY).orEmpty()
        searchExpanded = savedInstanceState?.getBoolean(STATE_SEARCH_EXPANDED) ?: false
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, PREFERENCE_FOLDERS)
    }

    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
        ConcatAdapter(
            ConcatAdapter.Config.Builder().setStableIdMode(ConcatAdapter.Config.StableIdMode.ISOLATED_STABLE_IDS).build(),
            super.onCreateAdapter(preferenceScreen),
            folderListAdapter,
        )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, searchBack)

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.folder_list_option, menu)
                    configureFolderSearchView(menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        R.id.list_folders -> {
                            refreshFolderList()
                            true
                        }
                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )

        showFolderRoles(folderQuery.isBlank())
        folders.observeNotNull(viewLifecycleOwner) { result ->
            when (result) {
                DisplayFolderLoad.Loading, DisplayFolderLoad.Failed -> {
                    physicalFolders = null
                    folderItems = null
                    folderListAdapter.submitList(emptyList())
                    folderListStatus = if (result == DisplayFolderLoad.Failed) FolderCatalogStatus.Failed else FolderCatalogStatus.Loading
                }
                is DisplayFolderLoad.Loaded -> {
                    physicalFolders = result.folders
                    rebuildFolderRows()
                }
            }
        }
    }

    internal override fun onFolderAssignmentsChanged(account: LegacyAccount) {
        if (account.id != accountId) return
        val roles = FolderRole.entries.mapNotNull { role ->
            val assignment = account.specialFolderAssignment(role.type)
            assignment.folderId?.takeIf { assignment.importedServerId == null }?.let { it to role }
        }.groupBy({ it.first }, { it.second })
        val types = buildMap {
            for ((id, resolved) in roles) put(id, iconPriority.first { it in resolved }.type)
            account.inboxFolderId?.let { put(it, FolderType.INBOX) }
        }
        if (assignedRoles == roles && assignedTypes == types) return
        assignedRoles = roles
        assignedTypes = types
        rebuildFolderRows()
    }

    private fun rebuildFolderRows() {
        val physical = physicalFolders ?: return
        folderItems = physical.map { display ->
            val folder = display.folder
            val type = if (folder.isLocalOnly || assignedTypes == null) folder.type else assignedTypes?.get(folder.id) ?: FolderType.REGULAR
            val labels = if (folder.isLocalOnly) emptyList() else assignedRoles[folder.id].orEmpty().map { getString(it.label) }
            FolderListItem(
                folderId = folder.id,
                folderIconResource = folderIconProvider.getFolderIcon(type),
                displayName = folderNameFormatter.displayName(if (folder.type == type) folder else folder.copy(type = type)),
                roles = labels,
            )
        }
        updateFolderList()
    }

    internal override fun retryFolderList() = viewModel.retryFolders()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FOLDER_QUERY, folderQuery)
        outState.putBoolean(STATE_SEARCH_EXPANDED, searchExpanded)
    }

    override fun onDestroyView() {
        clearSearchView()
        super.onDestroyView()
    }

    private fun openFolderSettings(folderId: Long) {
        val viewState = viewLifecycleOwnerLiveData.value?.lifecycle?.currentState
        if (viewState?.isAtLeast(Lifecycle.State.RESUMED) != true) return
        if (activity is AccountSettingsActivity) {
            startActivity(ManageFoldersActivity.folderSettingsIntent(requireContext(), accountId, folderId, singleFolder = true))
            return
        }
        val controller = findNavController()
        if (controller.currentDestination?.id != R.id.manageFoldersScreen) return

        controller.openFolderSettings(accountId.toString(), folderId)
    }

    private fun configureFolderSearchView(menu: Menu) {
        clearSearchView()
        val folderMenuItem = menu.findItem(R.id.filter_folders)
        searchMenuItem = folderMenuItem
        val folderSearchView = folderMenuItem.actionView as NativeSearchView
        folderSearchView.queryHint = getString(R.string.folder_list_filter_hint)
        folderSearchView.setQuery(folderQuery, false)
        val owner = viewLifecycleOwner
        folderSearchView.setOnQueryTextListener(
            object : NativeSearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean = true

                override fun onQueryTextChange(newText: String): Boolean {
                    if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) updateQuery(newText)
                    return true
                }
            },
        )
        folderMenuItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                searchExpanded = true
                searchBack.isEnabled = true
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    searchExpanded = false
                    searchBack.isEnabled = false
                    updateQuery("")
                }
                return true
            }
        })
        if (searchExpanded) {
            requireView().post {
                if (searchMenuItem === folderMenuItem && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    folderMenuItem.expandActionView()
                }
            }
        }
    }

    private fun clearSearchView() {
        (searchMenuItem?.actionView as? NativeSearchView)?.setOnQueryTextListener(null)
        searchMenuItem?.setOnActionExpandListener(null)
        searchMenuItem = null
        searchBack.isEnabled = false
    }

    private fun updateQuery(query: String) {
        if (folderQuery == query) return
        folderQuery = query
        updateFolderList()
    }

    private fun refreshFolderList() {
        messagingController.refreshFolderList(accountId)
    }

    private fun updateFolderList() {
        val query = folderQuery
        showFolderRoles(query.isBlank())
        val items = folderItems ?: return
        val owner = viewLifecycleOwner
        folderListAdapter.submitFilteredFolders(items, query) { visibleRows ->
            if (owner.lifecycle.currentState != Lifecycle.State.DESTROYED && folderItems === items && folderQuery == query) {
                folderListStatus = when {
                    items.isEmpty() -> FolderCatalogStatus.Empty
                    visibleRows.isEmpty() -> FolderCatalogStatus.NoMatches
                    else -> FolderCatalogStatus.Ready
                }
            }
        }
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"

        // FolderTypeMapper priority, applied to resolved assignments only.
        private val iconPriority = listOf(FolderRole.Sent, FolderRole.Trash, FolderRole.Drafts, FolderRole.Archive, FolderRole.Spam)

        private const val STATE_FOLDER_QUERY = "folderQuery"
        private const val STATE_SEARCH_EXPANDED = "searchExpanded"
    }
}


internal fun androidx.navigation.NavController.openFolderSettings(accountId: String, folderId: Long) {
    val arguments = Bundle().apply {
        putString(FolderSettingsFragment.EXTRA_ACCOUNT, accountId)
        putLong(FolderSettingsFragment.EXTRA_FOLDER_ID, folderId)
    }
    navigate(R.id.action_manageFoldersScreen_to_folderSettingsScreen, arguments)
}
