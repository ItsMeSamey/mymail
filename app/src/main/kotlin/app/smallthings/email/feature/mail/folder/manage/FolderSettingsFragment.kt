package app.smallthings.email.legacy.ui.managefolders

import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.livedata.observeNotNull
import app.smallthings.email.legacy.ui.settings.general.bindNativePreferenceEdges
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import app.smallthings.email.android.R as BaseR

class FolderSettingsFragment : PreferenceFragmentCompat(), ConfirmationDialogFragmentListener {
    private val viewModel: FolderSettingsViewModel by viewModel()
    private val folderNameFormatter: FolderNameFormatter by inject()
    private val accountId by lazy {
        AccountIdFactory.of(requireNotNull(requireArguments().getString(EXTRA_ACCOUNT)))
    }
    private val folderId by lazy { requireArguments().getLong(EXTRA_FOLDER_ID) }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        // Set empty preferences resource while data is being loaded
        setPreferencesFromResource(R.xml.empty_preferences, null)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ui = view.context.reverbUiEnvironment()
        view.background = ui.appearance.backdrops.pageBackground(ui.colors)
        setDivider(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
            listView.itemAnimator = null
        } else {
            (listView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        }

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.folder_settings_option, menu)

                    val clearFolderItem = menu.findItem(R.id.clear_local_folder)
                    clearFolderItem.isVisible = viewModel.showClearFolderInMenu
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        R.id.clear_local_folder -> {
                            viewModel.showClearFolderConfirmationDialog()
                            true
                        }
                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )

        var displayedStore: FolderSettingsDataStore? = null
        viewModel.getFolderSettingsLiveData(accountId, folderId)
            .observeNotNull(viewLifecycleOwner) { folderSettingsResult ->
                when (folderSettingsResult) {
                    is FolderNotFound -> navigateBack()
                    is FolderSettingsData -> {
                        if (displayedStore !== folderSettingsResult.dataStore) {
                            initPreferences(folderSettingsResult)
                            displayedStore = folderSettingsResult.dataStore
                        }
                        setCategoryTitle(folderSettingsResult)
                        updateMenu()
                        setPreferenceVisibility(folderSettingsResult)
                    }
                }
            }

        viewModel.getActionEvents().observeNotNull(viewLifecycleOwner) { handleActionEvents(it) }
    }

    // AndroidX owns the preference data model; each row renders retained native controls.
    @Suppress("RestrictedApi")
    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
        object : PreferenceGroupAdapter(preferenceScreen) {
            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                val current = getItem(position) ?: return
                fun samePanel(other: Preference?): Boolean =
                    other != null && other.parent === current.parent &&
                        other.layoutResource == R.layout.preference_reverb && other !is PreferenceCategory
                val previous = if (position > 0) getItem(position - 1) else null
                val next = if (position + 1 < itemCount) getItem(position + 1) else null
                bindNativePreferenceEdges(holder, first = !samePanel(previous), last = !samePanel(next))
            }
        }

    private fun navigateBack() {
        if (!findNavController().popBackStack()) requireActivity().finish()
    }

    private fun initPreferences(folderSettings: FolderSettingsData) {
        preferenceManager.preferenceDataStore = folderSettings.dataStore
        setPreferencesFromResource(R.xml.folder_settings_preferences, null)

        folderSettings.dataStore.updates.observeNotNull(viewLifecycleOwner) {
            val category = requirePreference<PreferenceCategory>(PREFERENCE_TOP_CATEGORY)
            rebindFolderSettingValues(category, folderSettings.dataStore)
        }
        folderSettings.dataStore.saveFailures.observeNotNull(viewLifecycleOwner) {
            NativeNotice.make(requireView(), R.string.folder_settings_save_failed, NativeNotice.LENGTH_LONG).show()
        }
    }

    private fun updateMenu() {
        requireActivity().invalidateOptionsMenu()
    }

    private fun setCategoryTitle(folderSettings: FolderSettingsData) {
        val folderDisplayName = folderNameFormatter.displayName(folderSettings.folder)
        findPreference<Preference>(PREFERENCE_TOP_CATEGORY)!!.title = folderDisplayName
    }

    private fun handleActionEvents(action: Action) {
        when (action) {
            is Action.ShowClearFolderConfirmationDialog -> showClearFolderConfirmationDialog()
        }
    }

    private fun showClearFolderConfirmationDialog() {
        val manager = parentFragmentManager
        if (manager.isStateSaved || manager.findFragmentByTag(TAG_CLEAR_FOLDER_CONFIRMATION) != null) return

        val dialogFragment = ConfirmationDialogFragment.newDestructiveInstance(
            DIALOG_CLEAR_FOLDER,
            getString(R.string.dialog_confirm_clear_local_folder_title),
            getString(R.string.dialog_confirm_clear_local_folder_message),
            getString(R.string.dialog_confirm_clear_local_folder_action),
            getString(BaseR.string.cancel_action),
        )
        dialogFragment.setTargetFragment(this, REQUEST_CLEAR_FOLDER)
        dialogFragment.show(manager, TAG_CLEAR_FOLDER_CONFIRMATION)
    }

    private fun setPreferenceVisibility(folderSettings: FolderSettingsData) {
        val remote = !folderSettings.folder.isLocalOnly
        requirePreference<Preference>(PREFERENCE_SYNC).isVisible = remote
        requirePreference<Preference>(PREFERENCE_PUSH).isVisible = remote
        requirePreference<Preference>(PREFERENCE_NOTIFICATIONS).isVisible = remote
    }

    override fun doPositiveClick(dialogId: Int) {
        when (dialogId) {
            DIALOG_CLEAR_FOLDER -> {
                viewModel.onClearFolderConfirmation(accountId, folderId)
            }
        }
    }

    override fun doNegativeClick(dialogId: Int) = Unit

    override fun dialogCancelled(dialogId: Int) = Unit

    private fun <T : Preference> requirePreference(key: String): T {
        return findPreference(key) ?: error("Preference '$key' not found")
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"
        const val EXTRA_FOLDER_ID = "folderId"

        private const val DIALOG_CLEAR_FOLDER = 1
        private const val REQUEST_CLEAR_FOLDER = 1
        private const val TAG_CLEAR_FOLDER_CONFIRMATION = "clear_folder_confirmation"

        private const val PREFERENCE_TOP_CATEGORY = "folder_settings"
        private const val PREFERENCE_SYNC = "folder_settings_sync"
        private const val PREFERENCE_PUSH = "folder_settings_push"
        private const val PREFERENCE_NOTIFICATIONS = "folder_settings_notifications"
    }
}

internal fun rebindFolderSettingValues(group: PreferenceGroup, dataStore: FolderSettingsDataStore) {
    // An inactive observer can receive just the last completion; reread every toggle, including pending edits.
    for (index in 0 until group.preferenceCount) {
        val preference = group.getPreference(index) as? TwoStatePreference ?: continue
        val checked = dataStore.getBoolean(preference.key, preference.isChecked)
        if (preference.isChecked != checked) {
            val wasPersistent = preference.isPersistent
            preference.isPersistent = false
            preference.isChecked = checked
            preference.isPersistent = wasPersistent
        }
    }
}
