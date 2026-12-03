package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.feature.mcp.api.McpSettingsNavigation
import app.smallthings.email.android.R as McpR
import android.content.Intent
import android.os.Bundle
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.view.MenuProvider
import androidx.core.view.doOnNextLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.preferenceValue
import app.smallthings.email.legacy.view.DraggableFrameLayout
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.GenericItem
import com.mikepenz.fastadapter.adapters.ItemAdapter
import com.mikepenz.fastadapter.drag.ItemTouchCallback
import com.mikepenz.fastadapter.drag.SimpleDragCallback
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import smallthingz.ui.components.NativeThemeMode
import app.smallthings.email.android.R as SettingsImportR

class SettingsListFragment : Fragment(), ItemTouchCallback {
    private val viewModel: SettingsViewModel by viewModel()
    private val mcpSettingsNavigation: McpSettingsNavigation by inject()

    private val displayCoreSettings: DisplayCoreSettingsPreferenceManager by inject()
    private val generalSettingsDataStore: GeneralSettingsDataStore by inject()
    private var dropdowns: ReverbDropdownOwner? = null

    private lateinit var itemAdapter: ItemAdapter<GenericItem>

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_settings_list, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ui = requireContext().reverbUiEnvironment()
        view.background = ui.appearance.backdrops.pageBackground(ui.colors)

        val owner = viewLifecycleOwner
        dropdowns = ReverbDropdownOwner(view) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        requireActivity().addMenuProvider(settingsSearchMenu, owner, Lifecycle.State.RESUMED)

        initializeSettingsList(recyclerView = view.findViewById(R.id.settings_list))
        observeAccounts()
        val destination = findNavController().getBackStackEntry(R.id.settingsListScreen)
        destination.savedStateHandle.getLiveData<Boolean>(SettingsActivity.REVEAL_LANGUAGE)
            .observe(viewLifecycleOwner) { reveal ->
                if (!reveal) return@observe
                destination.savedStateHandle[SettingsActivity.REVEAL_LANGUAGE] = false
                val list = view.findViewById<RecyclerView>(R.id.settings_list)
                val position = itemAdapter.adapterItems.indexOfFirst { it is SettingsLanguageItem }
                if (position < 0) return@observe
                list.scrollToPosition(position)
                list.doOnNextLayout {
                    list.findViewHolderForAdapterPosition(position)?.itemView
                        ?.findViewById<View>(R.id.settings_list_language_item)?.requestFocus()
                }
            }
    }

    private val settingsSearchMenu = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menu.add(Menu.NONE, R.id.search, Menu.NONE, R.string.search_action)
                .setIcon(Icons.Outlined.Search)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            if (menuItem.itemId != R.id.search) return false
            startActivity(GeneralSettingsActivity.getSearchIntent(requireContext()))
            return true
        }
    }

    override fun onStop() {
        dropdowns?.dismiss()
        super.onStop()
    }

    override fun onDestroyView() {
        view?.findViewById<RecyclerView>(R.id.settings_list)?.adapter = null
        dropdowns?.close()
        dropdowns = null
        super.onDestroyView()
    }

    private fun initializeSettingsList(recyclerView: RecyclerView) {
        itemAdapter = ItemAdapter()

        val touchCallBack = SimpleDragCallback(this).apply {
            setIsDragEnabled(true)
        }
        val touchHelper = ItemTouchHelper(touchCallBack)

        val settingsListAdapter = FastAdapter.with(itemAdapter).apply {
            setHasStableIds(true)
            onClickListener = { _, _, item, _ ->
                handleItemClick(item)
                true
            }
            addEventHook(
                DragHandleTouchEvent { position ->
                    recyclerView.findViewHolderForAdapterPosition(position)?.let { viewHolder ->
                        touchHelper.startDrag(viewHolder)
                    }
                },
            )
        }

        recyclerView.adapter = settingsListAdapter
        recyclerView.layoutManager = LinearLayoutManager(context)
        touchHelper.attachToRecyclerView(recyclerView)
    }

    private fun observeAccounts() {
        var displayedAccounts = viewModel.accounts.value.orEmpty()
        populateSettingsList(displayedAccounts)
        viewModel.accounts.observeNotNull(viewLifecycleOwner) { accounts ->
            if (accounts.isEmpty()) {
                launchOnboarding()
            } else if (accounts != displayedAccounts) {
                displayedAccounts = accounts
                populateSettingsList(accounts)
            }
        }
    }

    private fun populateSettingsList(accounts: List<SettingsAccount>) {
        val listItems = buildSettingsList {
            addTheme(displayCoreSettings, checkNotNull(dropdowns)) { mode ->
                generalSettingsDataStore.putString("theme", mode.preferenceValue())
                true
            }
            addLanguage(generalSettingsDataStore, checkNotNull(dropdowns))
            addSettingsScreen("display_preferences", R.string.display_preferences, Icons.Outlined.Monitor)
            addSettingsScreen("interaction_preferences", R.string.interaction_preferences, Icons.Outlined.TouchApp)
            addSettingsScreen("storage_preferences", R.string.email_storage_preferences, Icons.Outlined.Save)
            if (BuildConfig.FEATURE_DEBUG) {
                addSettingsScreen("debug_preferences", R.string.debug_preferences, Icons.Outlined.BugReport)
            }

            addCallback(
                text = getString(McpR.string.mcp_connected_apps),
                icon = McpR.drawable.mcp_agent_access_icon,
            ) { mcpSettingsNavigation.open(requireContext()) }

            addSection(title = getString(R.string.accounts_title)) {
                val isDraggable = accounts.size > 1
                for (account in accounts) {
                    addAccount(account, isDraggable) { offset -> moveAccountBy(account, offset) }
                }

                addAction(
                    text = getString(R.string.add_account_action),
                    navigationAction = R.id.action_settingsListScreen_to_addAccountScreen,
                    icon = Icons.Outlined.Add,
                )
            }

            addSection(title = getString(R.string.settings_list_backup_category)) {
                addAction(
                    text = getString(R.string.settings_export_title),
                    navigationAction = R.id.action_settingsListScreen_to_settingsExportScreen,
                    icon = Icons.Outlined.Upload,
                )

                addAction(
                    text = getString(SettingsImportR.string.settings_import_title),
                    navigationAction = R.id.action_settingsListScreen_to_settingsImportScreen,
                    icon = Icons.Outlined.Download,
                )
            }
        }

        itemAdapter.setNewList(listItems)
    }

    private fun SettingsListBuilder.addSettingsScreen(
        rootKey: String,
        @StringRes title: Int,
        @DrawableRes icon: Int,
    ) {
        addIntent(
            text = getString(title),
            icon = icon,
            intent = GeneralSettingsActivity.getIntent(requireContext(), rootKey),
        )
    }

    private fun handleItemClick(item: GenericItem) {
        when (item) {
            is AccountItem -> launchAccountSettings(item.account)
            is IntentItem -> startActivity(item.intent)
            is SettingsActionItem -> findNavController().navigate(item.navigationAction)
            is SettingsCallbackItem -> item.action()
        }
    }

    private fun moveAccountBy(account: SettingsAccount, offset: Int): Boolean {
        val accounts = itemAdapter.adapterItems.filterIsInstance<AccountItem>()
        val oldPosition = accounts.indexOfFirst { it.account.id == account.id }
        val nextPosition = oldPosition + offset
        if (oldPosition < 0 || nextPosition !in accounts.indices) return false
        viewModel.moveAccount(account.id, nextPosition)
        return true
    }

    private fun launchAccountSettings(account: SettingsAccount) {
        AccountSettingsActivity.start(requireActivity(), account.id.toString())
    }

    private fun launchOnboarding() {
        FeatureLauncherActivity.launch(requireActivity(), FeatureLauncherTarget.Onboarding)

        requireActivity().finishAffinity()
    }

    private fun buildSettingsList(block: SettingsListBuilder.() -> Unit): List<GenericItem> {
        return SettingsListBuilder().apply(block).toList()
    }

    internal class SettingsListBuilder {
        private val settingsList = mutableListOf<GenericItem>()
        private var itemId = 0L

        fun addTheme(
            settings: DisplayCoreSettingsPreferenceManager,
            dropdowns: ReverbDropdownOwner,
            onSelection: (NativeThemeMode) -> Boolean,
        ) {
            // Keep the other home rows' stable identities across the new selector.
            settingsList.add(SettingsThemeItem(settings, dropdowns, onSelection))
        }

        fun addLanguage(settings: GeneralSettingsDataStore, dropdowns: ReverbDropdownOwner) {
            settingsList.add(SettingsLanguageItem(settings, dropdowns))
        }

        fun addAction(text: String, @IdRes navigationAction: Int, @DrawableRes icon: Int) {
            itemId++
            settingsList.add(SettingsActionItem(itemId, text, navigationAction, icon))
        }

        fun addCallback(text: String, @DrawableRes icon: Int, action: () -> Unit) {
            itemId++
            settingsList.add(SettingsCallbackItem(itemId, text, icon, action))
        }

        fun addAccount(account: SettingsAccount, isDraggable: Boolean, moveBy: (Int) -> Boolean) {
            settingsList.add(AccountItem(account, isDraggable, moveBy))
        }

        fun addIntent(text: String, @DrawableRes icon: Int, intent: Intent) {
            itemId++
            settingsList.add(IntentItem(itemId, text, icon, intent))
        }

        fun addSection(title: String, block: SettingsListBuilder.() -> Unit) {
            itemId++
            settingsList.add(SettingsDividerItem(itemId, title))
            block()
        }

        fun toList(): List<GenericItem> {
            updateNativeSettingsPanelEdges(settingsList)
            return settingsList
        }
    }

    override fun itemTouchStartDrag(viewHolder: RecyclerView.ViewHolder) {
        (viewHolder.itemView as DraggableFrameLayout).isDragged = true
    }

    override fun itemTouchStopDrag(viewHolder: RecyclerView.ViewHolder) {
        (viewHolder.itemView as DraggableFrameLayout).isDragged = false
    }

    override fun itemTouchOnMove(oldPosition: Int, newPosition: Int): Boolean {
        val firstDropPosition = itemAdapter.adapterItems.indexOfFirst { it is AccountItem }
        val lastDropPosition = itemAdapter.adapterItems.indexOfLast { it is AccountItem }

        val accountPositions = firstDropPosition..lastDropPosition
        if (firstDropPosition < 0 || oldPosition !in accountPositions || newPosition !in accountPositions) return false
        if (oldPosition == newPosition) return true

        moveSettingsListItem(itemAdapter, oldPosition, newPosition)
        if (oldPosition == firstDropPosition || newPosition == firstDropPosition ||
            oldPosition == lastDropPosition || newPosition == lastDropPosition
        ) {
            val items = itemAdapter.adapterItems
            val adapter = view?.findViewById<RecyclerView>(R.id.settings_list)?.adapter
            for (position in minOf(oldPosition, newPosition)..maxOf(oldPosition, newPosition)) {
                val item = items[position] as AccountItem
                val canMoveUp = item.isDraggable && position > firstDropPosition
                val canMoveDown = item.isDraggable && position < lastDropPosition
                val panelFirst = items.getOrNull(position - 1) !is NativeSettingsPanelItem
                val panelLast = items.getOrNull(position + 1) !is NativeSettingsPanelItem
                if (item.canMoveUp == canMoveUp && item.canMoveDown == canMoveDown &&
                    item.panelFirst == panelFirst && item.panelLast == panelLast
                ) continue
                item.canMoveUp = canMoveUp
                item.canMoveDown = canMoveDown
                item.panelFirst = panelFirst
                item.panelLast = panelLast
                adapter?.notifyItemChanged(position, AccountItem.ORDER_CHANGED)
            }
        }
        return true
    }

    override fun itemTouchDropped(oldPosition: Int, newPosition: Int) {
        if (oldPosition == newPosition) return

        val account = (itemAdapter.getAdapterItem(newPosition) as AccountItem).account
        val firstAccountPosition = itemAdapter.adapterItems.indexOfFirst { it is AccountItem }
        val newAccountPosition = newPosition - firstAccountPosition

        viewModel.moveAccount(account.id, newAccountPosition)
    }
}
