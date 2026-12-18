package app.smallthings.email.legacy.ui.settings.general

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import app.smallthings.email.core.preference.display.DisplaySettingsPreferenceManager
import app.smallthings.email.legacy.LegacyMail
import kotlinx.coroutines.flow.combine
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.smallthingz.ui.NativeStorageOverview
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.work.WorkInfo
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.observe
import app.smallthings.email.legacy.ui.settings.notificationactions.NotificationActionsSettingsActivity
import app.smallthings.email.legacy.ui.settings.remove
import app.smallthings.email.legacy.view.ReaderImageStore
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

class GeneralSettingsFragment : PreferenceFragmentCompat() {
    private val viewModel: GeneralSettingsViewModel by viewModel()
    private val dataStore: GeneralSettingsDataStore by inject()
    private val displaySettings: DisplaySettingsPreferenceManager by inject()
    private val interactionSettings: InteractionSettingsPreferenceManager by inject()
    private val networkSettings: NetworkSettingsPreferenceManager by inject()
    private val localStorage: LocalStorageManager by inject()
    private val featureFlagProvider: FeatureFlagProvider by inject()
    private val jobManager: LegacyMailJobManager by inject()

    private var rootKey: String? = null
    private var currentUiState: GeneralSettingsUiState? = null
    private var snackbar: NativeNotice? = null
    private var dropdowns: ReverbDropdownOwner? = null
    private val storageUsageRefresh = StorageUsageRefresh()
    private var choiceSheet: ReverbPreferenceSheet? = null
    private var choiceKey: String? = null
    private var choiceDraft: Set<String>? = null
    private var choiceMultiChanged = false

    private val exportLogsResultContract = registerForActivityResult(CreateDocument("text/plain")) { contentUri ->
        if (BuildConfig.FEATURE_DEBUG && contentUri != null) {
            viewModel.exportLogs(contentUri)
        }
    }

    private val exportSyncDebugLogsResultContract =
        registerForActivityResult(CreateDocument("text/plain")) { contentUri ->
            if (BuildConfig.FEATURE_DEBUG && contentUri != null) {
                viewModel.fileExport(contentUri.toString())
            }
        }
    private val choseFileSyncDebugLogsResultContract =
        registerForActivityResult(CreateDocument("text/plain")) { contentUri ->
            if (!BuildConfig.FEATURE_DEBUG) return@registerForActivityResult
            val checkBox = findPreference<TwoStatePreference>(PREFERENCE_SYNC_DEBUG_LOGGING)
                ?: return@registerForActivityResult
            if (checkBox.isChecked || !checkBox.isEnabled) return@registerForActivityResult

            val resolver = requireContext().contentResolver
            checkBox.isEnabled = false
            lifecycleScope.launch {
                try {
                    val work = admitSyncDebugLogging(
                        destination = contentUri,
                        grantAccess = { resolver.acquireSyncDebugLogGrant(it) },
                        schedule = jobManager::scheduleDebugLogLimit,
                        enable = { checkBox.isChecked = true },
                    )
                    work?.observe(this@GeneralSettingsFragment) { workInfo ->
                        when (workInfo?.state) {
                            WorkInfo.State.SUCCEEDED -> viewModel.showExportSnackbar(true)
                            WorkInfo.State.FAILED -> viewModel.showExportSnackbar(false)
                            else -> Unit
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    viewModel.showExportSnackbar(false)
                } finally {
                    checkBox.isEnabled = true
                }
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        choiceKey = savedInstanceState?.getString(CHOICE_KEY)
        choiceDraft = savedInstanceState?.getStringArrayList(CHOICE_DRAFT)?.toSet()
        choiceMultiChanged = savedInstanceState?.getBoolean(CHOICE_MULTI_CHANGED) ?: false
        preferenceManager.preferenceDataStore = dataStore
        val resolvedRootKey = canonicalGeneralSettingsRoot(rootKey)
        this.rootKey = resolvedRootKey
        if (!BuildConfig.FEATURE_DEBUG && resolvedRootKey == PREFERENCE_SCREEN_DEBUGGING) {
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
            return
        }
        val section = GeneralSettingsSection.fromKey(resolvedRootKey)
        setPreferencesFromResource(section?.preferences ?: R.xml.general_settings, null)
        if (!BuildConfig.FEATURE_DEBUG && section == null) {
            findPreference<Preference>(PREFERENCE_SCREEN_DEBUGGING)?.remove()
        }
        bindSectionLinks(section)

        findPreference<Preference>("notification_actions_settings")?.onPreferenceClickListener =
            Preference.OnPreferenceClickListener {
                context?.let { NotificationActionsSettingsActivity.start(it) }
                true
            }

        if (section == GeneralSettingsSection.MessageList) {
            featureFlagProvider.provide(GeneratedFeatureFlagKey.DISABLE_FONT_SIZE_CONFIG).onEnabled {
                findPreference<Preference>(GeneralSettingsSection.Fonts.key).remove()
            }
        }
        if (BuildConfig.FEATURE_DEBUG && section == GeneralSettingsSection.Debugging) setupDebugPreferences()
    }

    private fun bindSectionLinks(currentSection: GeneralSettingsSection?) {
        val host = activity as? OnPreferenceStartScreenCallback ?: return
        for (section in GeneralSettingsSection.entries) {
            if (section == currentSection) continue
            val link = findPreference<PreferenceScreen>(section.key) ?: continue
            link.setOnPreferenceClickListener { host.onPreferenceStartScreen(this, link) }
        }
    }

    private fun setupDebugPreferences() {
        val listener = Preference.OnPreferenceChangeListener { _, newValue ->
            if (!BuildConfig.FEATURE_DEBUG) return@OnPreferenceChangeListener false
            if (!(newValue as Boolean)) {
                jobManager.cancelDebugLogLimit()
                exportSyncDebugLogsResultContract.launch(formatFileExportUriString())
            } else {
                try {
                    choseFileSyncDebugLogsResultContract.launch(formatFileExportUriString())
                } catch (_: ActivityNotFoundException) {
                    viewModel.showExportSnackbar(false)
                }
                // Enable only after a destination was chosen and the timer was enqueued.
                return@OnPreferenceChangeListener false
            }
            true
        }
        findPreference<Preference>(PREFERENCE_SYNC_DEBUG_LOGGING)?.onPreferenceChangeListener = listener
        findPreference<Preference>("debug_secret_debug_screen")?.onPreferenceClickListener =
            Preference.OnPreferenceClickListener {
                viewModel.onOpenSecretDebugScreen(requireContext())
                true
            }
    }

    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> {
        preferenceManager.preferenceComparisonCallback = PreferenceManager.SimplePreferenceComparisonCallback()
        return SettingsPanels(preferenceScreen, dropdowns = { dropdowns }) { handler ->
            if (choiceSheet != null) handler.post { choiceSheet?.refresh() }
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference is MultiSelectListPreference) {
            showChoiceSheet(preference)
        } else if (preference !is ListPreference) {
            super.onDisplayPreferenceDialog(preference)
        }
    }

    private fun showChoiceSheet(preference: Preference) {
        if (preference !is MultiSelectListPreference || !preference.isEnabled || choiceSheet != null) return
        val restoringSamePreference = choiceKey == preference.key
        val draft = choiceDraft.takeIf { restoringSamePreference } ?: preference.values.toSet()
        if (!restoringSamePreference) choiceMultiChanged = false
        choiceKey = preference.key
        choiceDraft = draft
        choiceSheet = ReverbPreferenceSheet(
            anchor = requireView(),
            preference = preference,
            restoredDraft = draft,
            restoredMultiChanged = choiceMultiChanged,
            onMultiChanged = { choiceMultiChanged = true },
            onDraftChanged = { choiceDraft = it },
            onClosed = {
                choiceSheet = null
                choiceKey = null
                choiceDraft = null
                choiceMultiChanged = false
            },
        ).also { it.show() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(CHOICE_MULTI_CHANGED, choiceMultiChanged)
        outState.putString(CHOICE_KEY, choiceKey)
        choiceDraft?.let { outState.putStringArrayList(CHOICE_DRAFT, ArrayList(it)) }
        super.onSaveInstanceState(outState)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        storageUsageRefresh.setHidden(hidden)
    }

    override fun onPause() {
        dropdowns?.dismiss()
        super.onPause()
    }

    override fun onDestroyView() {
        dropdowns?.close()
        dropdowns = null
        choiceSheet?.close()
        choiceSheet = null
        super.onDestroyView()
        dismissSnackbar()
    }

    override fun onResume() {
        super.onResume()
        requireActivity().title = preferenceScreen.title
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.background = view.context.nativePageBackground()
        val owner = viewLifecycleOwner
        dropdowns = ReverbDropdownOwner(view) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }

        super.onViewCreated(view, savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
            listView.itemAnimator = null
        } else {
            (listView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        }
        choiceKey?.let { key ->
            view.post {
                if (view.isAttachedToWindow && choiceSheet == null) {
                    findPreference<Preference>(key)?.let(::showChoiceSheet)
                }
            }
        }
        findPreference<MessageListPreviewPreference>("message_list_sample")?.let { preview ->
            val fonts = LegacyMail.fontSizes
            preview.update(displaySettings.getConfig(), fonts)
            owner.lifecycleScope.launch {
                owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    displaySettings.getConfigFlow().combine(fonts.messageListChanges) { display, _ -> display }
                        .collect { display -> preview.update(display, fonts) }
                }
            }
        }
        if (rootKey == GeneralSettingsSection.Interactions.key) observeInteractionChoices()
        if (rootKey == GeneralSettingsSection.Storage.key) {
            showStorageUsage()
        }
        if (BuildConfig.FEATURE_DEBUG && rootKey == PREFERENCE_SCREEN_DEBUGGING) setupDebugMenu()
    }

    private fun observeInteractionChoices() {
        val choices = listOf(
            "post_remove_navigation",
            "post_mark_as_unread_navigation",
            "swipe_action_left",
            "swipe_action_right",
        ).mapNotNull { findPreference<ListPreference>(it) }

        choices.forEach { choice ->
            choice.setOnPreferenceChangeListener { _, requested ->
                choice.value?.let { displayed ->
                    dataStore.commitInteractionChoice(choice.key, displayed, requested.toString())
                }
                // The settings owner has handled the request. Suppress AndroidX's unconditional write.
                refreshListChoice(choice)
                false
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                interactionSettings.getConfigFlow().collect {
                    choices.forEach { refreshListChoice(it) }
                }
            }
        }
    }

    private fun showStorageUsage() {
        val preference = findPreference<StorageUsagePreference>("storage_usage") ?: return
        val refresh = findPreference<Preference>("refresh_storage_usage") ?: return
        val unassigned = requireNotNull(findPreference<StorageCategoryPreference>("storage_unassigned"))
        val owner = viewLifecycleOwner
        val appContext = requireContext().applicationContext
        val presentation = StorageOverviewPresentation()
        preference.presentation = presentation
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                presentation.close()
                if (preference.presentation === presentation) {
                    preference.presentation = null
                    preference.refreshPresentation = null
                    preference.openCategory = null
                }
            }
        })
        preference.openCategory = { category ->
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !isHidden) {
                (activity as? GeneralSettingsActivity)?.openStorageCategory(category)
            }
        }
        val rows = visibleStorageCategories.associateWith { category ->
            requireNotNull(findPreference<StorageCategoryPreference>("storage_${category.name}")).apply {
                setOnPreferenceClickListener {
                    if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isHidden ||
                        preference.presentation !== presentation) return@setOnPreferenceClickListener false
                    val selected = presentation.select(visibleStorageCategories.indexOf(category))
                        ?: return@setOnPreferenceClickListener false
                    preference.openCategory?.invoke(selected)
                    true
                }
            }
        }
        var calculating = true
        var refreshFailed = false
        var updatedAtMillis: Long? = null
        fun updateRefreshSummary() {
            val updated = updatedAtMillis?.let { time ->
                val date = Date(time)
                getString(
                    R.string.email_storage_updated,
                    DateFormat.getMediumDateFormat(appContext).format(date),
                    DateFormat.getTimeFormat(appContext).format(date),
                )
            }
            val notes = presentation.frame?.let { presentation.scene.summary[1] }
            val status = when {
                notes == null -> getString(R.string.email_storage_unavailable)
                notes and NativeStorageOverview.REFRESH_CALCULATING != 0 -> getString(R.string.email_storage_calculating)
                notes and NativeStorageOverview.REFRESH_ERROR != 0 -> getString(R.string.email_storage_refresh_failed)
                else -> null
            }
            refresh.summary = listOfNotNull(status, updated).joinToString("\n")
        }
        fun updateRows() {
            if (preference.presentation !== presentation) return
            presentation.update(preference.usage, calculating, refreshFailed) { category ->
                dataStore.getString(category.policyKey, null)?.toIntOrNull()
            }
            if (!presentation.sync(preference.context)) {
                rows.values.forEach {
                    it.isSelectable = false
                    it.isVisible = false
                    it.setNativeMarker(0, 0)
                    it.summary = null
                }
                unassigned.isVisible = false
                unassigned.setNativeMarker(0, 0)
                unassigned.summary = null
                updateRefreshSummary()
                return
            }
            val scene = presentation.scene
            val percent = NumberFormat.getPercentInstance(resources.configuration.locales[0])
            fun share(bytes: Long) = percent.format(bytes.toDouble() / scene.totals[0])
            rows.entries.forEachIndexed { slot, (category, row) ->
                val flags = scene.rows[slot * 2]
                val bytes = presentation.rowBytes(slot)
                row.isVisible = flags and NativeStorageOverview.VISIBLE != 0
                row.isSelectable = flags and NativeStorageOverview.ACTIONABLE != 0
                row.setNativeMarker(scene.rows[slot * 2 + 1], scene.spacing[2])
                row.summary = listOfNotNull(
                    if (flags and NativeStorageOverview.SIZE != 0) appContext.storageSize(bytes) else null,
                    if (flags and NativeStorageOverview.SHARE != 0 && bytes != null) share(bytes) else null,
                    if (flags and NativeStorageOverview.POLICY != 0)
                        appContext.storagePolicy(category, presentation.limits[slot], bytes) else null,
                ).joinToString(" · ")
            }
            val residual = presentation.rowBytes(7)
            unassigned.isVisible = scene.rows[14] and NativeStorageOverview.VISIBLE != 0
            unassigned.setNativeMarker(scene.rows[15], scene.spacing[2])
            unassigned.summary = if (unassigned.isVisible && residual != null)
                "${appContext.storageSize(residual)} · ${share(residual)}" else null
        }
        preference.refreshPresentation = ::updateRows
        storageUsageRefresh.setHidden(isHidden)
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                networkSettings.getConfigFlow().collect { updateRows() }
            }
        }

        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val listener = Preference.OnPreferenceClickListener {
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && storageUsageRefresh.request()
                }
                refresh.onPreferenceClickListener = listener
                try {
                    storageUsageRefresh.collect(
                        cacheRevisions = ReaderImageStore.from(appContext).cacheRevisions,
                        renderedRevisions = app.smallthings.email.compat.html.cleaner.RenderedMessageCache.revisions,
                        read = { localStorage.overview() },
                        updates = localStorage::overviewUpdates,
                        cached = localStorage::cachedOverview,
                    ) { report, inProgress ->
                        calculating = inProgress
                        refreshFailed = report.refreshFailed
                        updatedAtMillis = report.updatedAtMillis
                        val changed = preference.usage != report.usage
                        preference.usage = report.usage
                        if (!changed) updateRows()
                        if (presentation.frame != null) updateRefreshSummary()
                    }
                } finally {
                    if (refresh.onPreferenceClickListener === listener) refresh.onPreferenceClickListener = null
                }
            }
        }
    }

    private fun refreshListChoice(choice: ListPreference) {
        val current = dataStore.getString(choice.key, choice.value)
        if (choice.value == current) return
        // AndroidX's setter normally persists. This value already belongs to the settings owner.
        val persistent = choice.isPersistent
        choice.isPersistent = false
        try {
            choice.value = current
        } finally {
            choice.isPersistent = persistent
        }
    }

    private fun setupDebugMenu() {
        viewModel.uiState.observe(viewLifecycleOwner) { uiState -> updateUiState(uiState) }
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.debug_settings_option, menu)
                }

                override fun onPrepareMenu(menu: Menu) {
                    currentUiState?.let { uiState ->
                        menu.findItem(R.id.exportLogs)?.isEnabled = uiState.isExportLogsMenuEnabled
                    }
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (!BuildConfig.FEATURE_DEBUG) return false
                    return when (menuItem.itemId) {
                        R.id.exportLogs -> {
                            exportLogsResultContract.launch(GeneralSettingsViewModel.DEFAULT_FILENAME)
                            true
                        }

                        R.id.exportSyncLogs -> {
                            exportSyncDebugLogsResultContract.launch(formatFileExportUriString())
                            true
                        }

                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )
    }


    private fun updateUiState(uiState: GeneralSettingsUiState) {
        val oldUiState = currentUiState
        currentUiState = uiState

        if (oldUiState?.isExportLogsMenuEnabled != uiState.isExportLogsMenuEnabled) {
            setExportLogsMenuEnabled()
        }

        if (oldUiState?.snackbarState != uiState.snackbarState) {
            setSnackbarState(uiState.snackbarState)
        }
    }

    private fun setExportLogsMenuEnabled() {
        requireActivity().invalidateOptionsMenu()
    }

    private fun setSnackbarState(snackbarState: SnackbarState) {
        when (snackbarState) {
            SnackbarState.Hidden -> dismissSnackbar()
            SnackbarState.ExportLogSuccess -> showSnackbar(R.string.debug_export_logs_success)
            SnackbarState.ExportLogFailure -> showSnackbar(R.string.debug_export_logs_failure)
        }
    }

    private fun dismissSnackbar() {
        snackbar?.dismiss()
        snackbar = null
    }

    private fun showSnackbar(message: Int) {
        NativeNotice.make(requireView(), message, NativeNotice.LENGTH_INDEFINITE)
            .also { snackbar = it }
            .show()
    }

    private fun formatFileExportUriString(): String {
        val now = Calendar.getInstance()
        return String.format(
            Locale.US,
            "%s_%s.txt",
            DEFAULT_SYNC_FILENAME,
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now.time),
        )
    }

    companion object {
        private const val CHOICE_KEY = "reverb.preference.choice"
        private const val CHOICE_DRAFT = "reverb.preference.choice.draft"
        private const val CHOICE_MULTI_CHANGED = "reverb.preference.choice.changed"
        private const val PREFERENCE_SYNC_DEBUG_LOGGING = "sync_debug_logging"
        private const val PREFERENCE_SCREEN_DEBUGGING = "debug_preferences"
        const val DEFAULT_SYNC_FILENAME = "email-sync-logs"

        fun create(rootKey: String? = null) = GeneralSettingsFragment().withArguments {
            putString(ARG_PREFERENCE_ROOT, canonicalGeneralSettingsRoot(rootKey))
        }
    }
}

internal suspend fun admitSyncDebugLogging(
    destination: Uri?,
    grantAccess: (Uri) -> (() -> Unit),
    schedule: suspend (String) -> Flow<WorkInfo?>,
    enable: () -> Unit,
): Flow<WorkInfo?>? {
    if (destination == null) return null
    val releaseNewGrant = grantAccess(destination)
    val work = try {
        schedule(destination.toString())
    } catch (error: Exception) {
        releaseNewGrant()
        throw error
    }
    enable()
    return work
}

private fun ContentResolver.acquireSyncDebugLogGrant(destination: Uri): () -> Unit {
    val readFlag = Intent.FLAG_GRANT_READ_URI_PERMISSION
    val writeFlag = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val previous = persistedUriPermissions.firstOrNull { it.uri == destination }
    var missing = 0
    if (previous?.isReadPermission != true) missing = missing or readFlag
    if (previous?.isWritePermission != true) missing = missing or writeFlag
    if (missing != 0) takePersistableUriPermission(destination, missing)
    return {
        if (missing != 0) {
            // A revoked provider grant is already released.
            try {
                releasePersistableUriPermission(destination, missing)
            } catch (_: SecurityException) {
                Unit
            }
        }
    }
}
