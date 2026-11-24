package app.smallthings.email.legacy.ui.managefolders

import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt

class ManageFoldersFragment : Fragment(R.layout.fragment_manage_folders) {
    private val viewModel: ManageFoldersViewModel by viewModel()
    private val folderNameFormatter: FolderNameFormatter by inject()
    private val messagingController: MessagingController by inject()
    private val folderIconProvider: FolderIconProvider by inject { parametersOf(requireActivity().theme) }

    private lateinit var accountId: AccountId
    private val folders by lazy { viewModel.getFolders(accountId) }
    private val folderListAdapter = FolderListAdapter(::openFolderSettings)
    private var folderList: RecyclerView? = null
    private var folderItems = emptyList<FolderListItem>()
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ui = view.context.reverbUiEnvironment()
        val topPadding = (ui.appearance.settingsSelectors.retentionSection.stackedGapDp * ui.textDensity.density)
            .roundToInt()
        folderList = view.findViewById<RecyclerView>(R.id.folderList).apply {
            updatePadding(top = topPadding)
            adapter = folderListAdapter
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
                itemAnimator = null
            } else {
                (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            }
        }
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

        folders.observeNotNull(viewLifecycleOwner) { displayFolders ->
            folderItems = displayFolders.map { displayFolder ->
                val folder = displayFolder.folder
                FolderListItem(
                    folderId = folder.id,
                    folderIconResource = folderIconProvider.getFolderIcon(folder.type),
                    displayName = folderNameFormatter.displayName(folder),
                )
            }
            updateFolderList()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_FOLDER_QUERY, folderQuery)
        outState.putBoolean(STATE_SEARCH_EXPANDED, searchExpanded)
    }

    override fun onDestroyView() {
        clearSearchView()
        folderList?.adapter = null
        folderList = null
        super.onDestroyView()
    }

    private fun openFolderSettings(folderId: Long) {
        val viewState = viewLifecycleOwnerLiveData.value?.lifecycle?.currentState
        if (viewState?.isAtLeast(Lifecycle.State.RESUMED) != true) return
        val controller = findNavController()
        if (controller.currentDestination?.id != R.id.manageFoldersScreen) return

        val folderSettingsArguments = Bundle().apply {
            putString(FolderSettingsFragment.EXTRA_ACCOUNT, accountId.toString())
            putLong(FolderSettingsFragment.EXTRA_FOLDER_ID, folderId)
        }
        controller.navigate(R.id.action_manageFoldersScreen_to_folderSettingsScreen, folderSettingsArguments)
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
        folderListAdapter.submitList(filterFolderRows(folderItems, folderQuery))
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"

        private const val STATE_FOLDER_QUERY = "folderQuery"
        private const val STATE_SEARCH_EXPANDED = "searchExpanded"
    }
}
