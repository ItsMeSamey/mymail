package app.smallthings.email.legacy.ui.managefolders

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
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
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.legacy.ui.settings.account.folderCatalogTypeLabels
import app.smallthings.email.compat.legacy.ui.folder.drawableResource
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

class ManageFoldersFragment : AccountSettingsFragment() {
    private val viewModel: ManageFoldersViewModel by viewModel()
    private val folderNameFormatter: FolderNameFormatter by inject()
    private val messagingController: MessagingController by inject()

    private lateinit var accountId: AccountId
    private val folders by lazy { viewModel.getFolders(accountId) }
    private val folderListAdapter = FolderListAdapter { folder -> openFolderSettings(folder.folderId) }
    private var physicalFolders: List<MailDisplayFolder>? = null
    private var assignedRoleLabels = emptyMap<Long, List<Int>>()
    private var assignedTypes: Map<Long, FolderType>? = null
    private var folderItems: List<FolderListItem>? = null
    private val search = FolderCatalogSearch(managed = true, changed = ::updateFolderList)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val arguments = arguments ?: error("Missing arguments")
        val accountIdRaw = arguments.getString(EXTRA_ACCOUNT) ?: error("Missing argument '$EXTRA_ACCOUNT'")
        accountId = AccountIdFactory.of(accountIdRaw)
        search.restore(savedInstanceState)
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
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, search.back)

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

        showFolderRoles(search.query.isBlank())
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
        val resolved = folderCatalogTypeLabels.mapNotNull { (type, label) ->
            val assignment = account.specialFolderAssignment(type)
            assignment.folderId?.takeIf { assignment.importedServerId == null }?.let { it to (type to label) }
        }.groupBy({ it.first }, { it.second })
        val types = buildMap {
            for ((id, roles) in resolved) {
                val mask = roles.fold(0) { mask, (type, _) -> mask or (1 shl (type.nativeRole - 1)) }
                put(id, FolderRoleBackend.assignedType(mask, forTitle = false))
            }
            account.inboxFolderId?.let { put(it, FolderType.INBOX) }
        }
        val labels = resolved.mapValues { (_, roles) -> roles.map { it.second } }
        if (assignedRoleLabels == labels && assignedTypes == types) return
        assignedRoleLabels = labels
        assignedTypes = types
        rebuildFolderRows()
    }

    private fun rebuildFolderRows() {
        val physical = physicalFolders ?: return
        folderItems = physical.map { display ->
            val folder = display.folder
            val type = if (folder.isLocalOnly || assignedTypes == null) folder.type else assignedTypes?.get(folder.id) ?: FolderType.REGULAR
            val labels = if (folder.isLocalOnly) emptyList() else assignedRoleLabels[folder.id].orEmpty().map { getString(it) }
            FolderListItem(
                folderId = folder.id,
                folderIconResource = type.drawableResource(),
                displayName = folderNameFormatter.displayName(if (folder.type == type) folder else folder.copy(type = type)),
                roles = labels,
            )
        }
        updateFolderList()
    }

    internal override fun retryFolderList() = viewModel.retryFolders()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        search.save(outState)
    }

    override fun onDestroyView() {
        search.clear()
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
        val owner = viewLifecycleOwner
        val ownsInput = { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        search.bind(menu, getString(R.string.folder_list_filter_hint), ::requireView, replay = ownsInput, current = ownsInput)
    }

    private fun refreshFolderList() {
        messagingController.refreshFolderList(accountId)
    }

    private fun updateFolderList() {
        val query = search.query
        showFolderRoles(query.isBlank())
        val items = folderItems ?: return
        val owner = viewLifecycleOwner
        folderListAdapter.submitFilteredFolders(items, query) { visibleRows ->
            if (owner.lifecycle.currentState != Lifecycle.State.DESTROYED && folderItems === items && search.query == query) {
                folderListStatus = when (FolderRoleBackend.catalogStatus(items.isEmpty(), visibleRows.isEmpty())) {
                    1 -> FolderCatalogStatus.Empty
                    2 -> FolderCatalogStatus.NoMatches
                    else -> FolderCatalogStatus.Ready
                }
            }
        }
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"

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
