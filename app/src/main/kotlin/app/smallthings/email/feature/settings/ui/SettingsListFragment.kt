package app.smallthings.email.legacy.ui.settings

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.preferenceValue
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.smallthingz.ui.SettingsHome.Action

class SettingsListFragment : Fragment(R.layout.fragment_settings_list) {
    private val viewModel: SettingsViewModel by viewModel()
    private val mcpSettingsNavigation: McpSettingsNavigation by inject()
    private val displayCoreSettings: DisplayCoreSettingsPreferenceManager by inject()
    private val generalSettingsDataStore: GeneralSettingsDataStore by inject()
    private var dropdowns: ReverbDropdownOwner? = null
    private var touchHelper: ItemTouchHelper? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.background = view.context.nativePageBackground()
        val owner = viewLifecycleOwner
        val dropdown = ReverbDropdownOwner(view) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        dropdowns = dropdown

        val list = view.findViewById<RecyclerView>(R.id.settings_list)
        val adapter = SettingsHomeAdapter(
            list, displayCoreSettings, dropdown, viewModel.accounts.value.orEmpty(), ::open,
            selectTheme = { mode ->
                generalSettingsDataStore.putString("theme", mode.preferenceValue())
                true
            },
            saveMove = viewModel::moveAccount,
        )
        list.layoutManager = LinearLayoutManager(view.context)
        list.adapter = adapter
        requireActivity().addMenuProvider(settingsMenu(adapter), owner, Lifecycle.State.RESUMED)
        touchHelper = ItemTouchHelper(adapter.drag).also {
            it.attachToRecyclerView(list)
            adapter.startDrag = it::startDrag
        }
        viewModel.accounts.observeNotNull(owner) { accounts ->
            if (accounts != adapter.accounts) adapter.publish(accounts)
            if (accounts.isEmpty()) {
                FeatureLauncherActivity.launch(requireActivity(), FeatureLauncherTarget.Onboarding)
                requireActivity().finishAffinity()
            }
        }
    }

    private fun settingsMenu(adapter: SettingsHomeAdapter) = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            if (adapter.toolbarAction != Action.Search) return
            menu.add(Menu.NONE, R.id.search, Menu.NONE, R.string.search_action)
                .setIcon(Icons.Outlined.Search)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            if (menuItem.itemId != R.id.search || adapter.toolbarAction != Action.Search) return false
            open(Action.Search, null)
            return true
        }
    }

    private fun open(action: Action, account: SettingsAccount?) {
        if (viewLifecycleOwner.lifecycle.currentState != Lifecycle.State.RESUMED ||
            findNavController().currentDestination?.id != R.id.settingsListScreen
        ) return
        fun general(key: String) = startActivity(GeneralSettingsActivity.getIntent(requireContext(), key))
        when (action) {
            Action.Search -> startActivity(GeneralSettingsActivity.getSearchIntent(requireContext()))
            Action.MessageList -> general("messagelist_preferences")
            Action.Interactions -> general("interaction_preferences")
            Action.Storage -> general("storage_preferences")
            Action.Debug -> general("debug_preferences")
            Action.ConnectedApps -> mcpSettingsNavigation.open(requireContext())
            Action.Account -> AccountSettingsActivity.start(requireActivity(), requireNotNull(account).id.toString())
            Action.AddAccount -> findNavController().navigate(R.id.action_settingsListScreen_to_addAccountScreen)
            Action.Export -> findNavController().navigate(R.id.action_settingsListScreen_to_settingsExportScreen)
            Action.Import -> findNavController().navigate(R.id.action_settingsListScreen_to_settingsImportScreen)
            Action.Theme, Action.Accounts, Action.Backup -> Unit
        }
    }

    override fun onStop() {
        dropdowns?.dismiss()
        super.onStop()
    }

    override fun onDestroyView() {
        val list = view?.findViewById<RecyclerView>(R.id.settings_list)
        list?.adapter = null
        touchHelper?.attachToRecyclerView(null)
        touchHelper = null
        dropdowns?.close()
        dropdowns = null
        super.onDestroyView()
    }
}
