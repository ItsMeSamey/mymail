package app.smallthings.email.legacy.ui.settings.account

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.TwoStatePreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.legacy.ui.settings.general.ReverbActionPreference
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.legacy.ui.settings.general.bindNative
import app.smallthings.email.legacy.ui.settings.general.bindNativePreferenceEdges
import app.smallthings.email.legacy.ui.settings.general.PreferenceRowBindings
import app.smallthings.email.legacy.ui.settings.general.bindReverbDropdownOwner
import app.smallthings.email.legacy.ui.settings.general.prepareCachedDropdownDetach
import app.smallthings.email.legacy.ui.settings.general.releaseCachedPreferenceDropdown
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.crypto.OpenPgpApiHelper
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationChannelManager.ChannelType
import app.smallthings.email.legacy.notification.NotificationSettingsUpdater
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.endtoend.AutocryptKeyTransferActivity
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.settings.onClick
import app.smallthings.email.legacy.ui.settings.oneTimeClickListener
import app.smallthings.email.legacy.ui.settings.remove
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.NO_OPENPGP_KEY
import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.AccountOverviewChoices
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.core.parameter.parametersOf
import org.openintents.openpgp.OpenPgpApiManager
import org.openintents.openpgp.util.OpenPgpKeyPreference
import org.openintents.openpgp.util.OpenPgpProviderUtil
import app.smallthings.email.legacy.ui.base.R as BaseR

class AccountSettingsFragment : PreferenceFragmentCompat(), ConfirmationDialogFragmentListener {
    private val viewModel: AccountSettingsViewModel by activityViewModel()
    private val dataStoreFactory: AccountSettingsDataStoreFactory by inject()
    private val openPgpApiManager: OpenPgpApiManager by inject { parametersOf(this) }
    private val messagingController: MessagingController by inject()
    private val accountRemover: BackgroundAccountRemover by inject()
    private val notificationChannelManager: NotificationChannelManager by inject()
    private val notificationSettingsUpdater: NotificationSettingsUpdater by inject()
    private val vibrator: Vibrator by inject()
    private val appNameProvider: AppNameProvider by inject()

    private val accountManager: LegacyAccountManager by inject()
    private val avatarDataMapper: AvatarDataMapper by inject()
    private val avatarEditor: AccountAvatarEditor by inject()

    private lateinit var dataStore: AccountSettingsDataStore

    private var notificationSoundPreference: NotificationSoundPreference? = null
    private var notificationLightPreference: ListPreference? = null
    private var notificationVibrationPreference: VibrationPreference? = null
    private var dropdowns: ReverbDropdownOwner? = null
    private var keepTopOnRetryInsert: (() -> Unit)? = null
    private var pendingMissingProviderNotice = false
    private val overviewChoices
        get() = mapOf(
            AccountOverviewChoiceField.SHOW_PICTURES to
                findPreference<ReverbDropdownPreference>(PREFERENCE_SHOW_PICTURES),
            AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT to
                findPreference<ReverbDropdownPreference>(PREFERENCE_REMOTE_SEARCH_LIMIT),
        )

    private val accountId: AccountId by lazy {
        checkNotNull(
            arguments?.getString(ARG_ACCOUNT_UUID)?.let { AccountIdFactory.of(it) },
        ) { "$ARG_ACCOUNT_UUID == null" }
    }

    private var title: CharSequence? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val account = getAccount()
        dataStore = dataStoreFactory.create(account)

        preferenceManager.preferenceDataStore = dataStore
        preferenceManager.preferenceComparisonCallback = PreferenceManager.SimplePreferenceComparisonCallback()
        val resource = when (rootKey) {
            PREFERENCE_FOLDERS -> R.xml.account_settings_folders
            PREFERENCE_NOTIFICATION_STYLE -> R.xml.account_settings_notifications
            PREFERENCE_OPENPGP -> R.xml.account_settings_openpgp
            else -> R.xml.account_settings
        }
        setPreferencesFromResource(resource, null)
        title = preferenceScreen.title

        when (preferenceScreen.key) {
            PREFERENCE_FOLDERS -> initializeFolderSettings(account.id)
            PREFERENCE_NOTIFICATION_STYLE -> initializeNotifications(account)
            PREFERENCE_MAIN -> initializeMainPreferences(account)
        }
    }

    @Suppress("RestrictedApi")
    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
        object : PreferenceGroupAdapter(preferenceScreen) {
            private val rowBindings = PreferenceRowBindings()
            // A non-recyclable transient holder can be discarded without an onViewRecycled callback.
            private val cachedDropdownHolders = java.util.Collections.newSetFromMap(
                java.util.WeakHashMap<PreferenceViewHolder, Boolean>(),
            )
            private val edgePayload = Any()
            private val mainHandler = Handler(Looper.getMainLooper())
            private var refreshPending = false

            init {
                registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() = scheduleRefresh()
                    override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                        if (positionStart == 0 && getItem(0)?.key == PREFERENCE_RETRY_FOLDERS) {
                            val keepTop = keepTopOnRetryInsert
                            keepTopOnRetryInsert = null
                            keepTop?.invoke()
                        }
                        scheduleRefresh()
                    }
                    override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) =
                        scheduleRefresh()
                    override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) =
                        scheduleRefresh()
                })
            }

            private fun scheduleRefresh() {
                if (refreshPending) return
                refreshPending = true
                mainHandler.post {
                    refreshPending = false
                    if (itemCount > 0) notifyItemRangeChanged(0, itemCount, edgePayload)
                }
            }

            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                val current = getItem(position)
                val cacheDropdown = preferenceScreen.key == PREFERENCE_MAIN &&
                    (current?.key == PREFERENCE_SHOW_PICTURES || current?.key == PREFERENCE_REMOTE_SEARCH_LIMIT)
                if (!cacheDropdown) releaseCachedDropdown(holder)
                bindReverbDropdownOwner(holder, dropdowns, rowBindings)
                super.onBindViewHolder(holder, position)
                if (cacheDropdown) cachedDropdownHolders.add(holder)
                if (current == null) return
                if (current is PreferenceScreen) bindNative(holder, current)
                bindEdges(holder, position)
            }

            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int, payloads: MutableList<Any>) {
                if (payloads.isNotEmpty() && payloads.all { it === edgePayload }) {
                    bindEdges(holder, position)
                } else {
                    super.onBindViewHolder(holder, position, payloads)
                }
            }

            private fun bindEdges(holder: PreferenceViewHolder, position: Int) {
                val current = getItem(position) ?: return
                if (current is AccountAvatarPreference) return
                fun samePanel(other: Preference?): Boolean =
                    other != null && other.parent === current.parent &&
                        other.layoutResource == R.layout.preference_reverb &&
                        other !is PreferenceCategory && other !is AccountAvatarPreference
                val previous = if (position > 0) getItem(position - 1) else null
                val next = if (position + 1 < itemCount) getItem(position + 1) else null
                bindNativePreferenceEdges(holder, first = !samePanel(previous), last = !samePanel(next))
            }

            private fun releaseCachedDropdown(holder: PreferenceViewHolder) {
                if (cachedDropdownHolders.remove(holder)) holder.releaseCachedPreferenceDropdown()
            }

            override fun onViewDetachedFromWindow(holder: PreferenceViewHolder) {
                if (holder in cachedDropdownHolders) holder.prepareCachedDropdownDetach()
                super.onViewDetachedFromWindow(holder)
            }

            override fun onViewRecycled(holder: PreferenceViewHolder) {
                releaseCachedDropdown(holder)
                super.onViewRecycled(holder)
            }

            override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
                cachedDropdownHolders.toList().forEach(::releaseCachedDropdown)
                keepTopOnRetryInsert = null
                mainHandler.removeCallbacksAndMessages(null)
                refreshPending = false
                super.onDetachedFromRecyclerView(recyclerView)
            }
        }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference is NotificationSoundPreference) {
            preference.onPreferenceClick(this, preference)
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        val fragment = when (preference) {
            is AutocryptPreferEncryptPreference -> AutocryptPreferEncryptDialogFragment()
            is VibrationPreference -> VibrationDialogFragment()
            is AccountNamePreference -> AccountNameDialogFragment()
            else -> null
        }
        if (fragment != null) {
            if (parentFragmentManager.findFragmentByTag(PREFERENCE_DIALOG_TAG) != null) return
            fragment.arguments = Bundle().apply { putString("key", preference.key) }
            fragment.setTargetFragment(this, 0)
            fragment.show(parentFragmentManager, PREFERENCE_DIALOG_TAG)
        } else if (preference !is ListPreference) {
            super.onDisplayPreferenceDialog(preference)
        }
    }

    override fun onPause() {
        dropdowns?.dismiss()
        super.onPause()
    }

    override fun onDestroyView() {
        keepTopOnRetryInsert = null
        findPreference<AccountAvatarPreference>(PREFERENCE_GENERAL)?.onEditAvatar = null
        dropdowns?.close()
        dropdowns = null
        overviewChoices.values.filterNotNull().forEach { preference ->
            preference.boundChoiceVersion = null
            preference.onBoundChoice = null
        }
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val owner = viewLifecycleOwner
        dropdowns = ReverbDropdownOwner(view) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        super.onViewCreated(view, savedInstanceState)
        val ui = requireContext().reverbUiEnvironment()
        view.background = ui.appearance.backdrops.pageBackground(ui.colors)
        setDivider(null)
        showMissingProviderNotice(view)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
            listView.itemAnimator = null
        } else {
            (listView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        }
        if (preferenceScreen.key == PREFERENCE_MAIN) {
            bindOverviewChoices(view, owner)
            addAccountMenu()
            findPreference<AccountAvatarPreference>(PREFERENCE_GENERAL)?.onEditAvatar = avatarEditor.attach(
                anchor = view,
                lifecycleOwner = viewLifecycleOwner,
                viewModelStoreOwner = this,
                accountId = accountId,
            )
            viewModel.getAccount(accountId).observe(viewLifecycleOwner) { account ->
                if (account != null) bindOverview(dataStore.bindOverview(account))
            }
        }
        if (preferenceScreen.key == PREFERENCE_FOLDERS) {
            viewModel.getAccount(accountId).observe(viewLifecycleOwner) { account ->
                if (account != null) {
                    dataStore.bindOverview(account)
                    findPreference<FolderListPreference>(PREFERENCE_AUTO_SELECT_FOLDER)?.let { preference ->
                        val value = dataStore.getString(PREFERENCE_AUTO_SELECT_FOLDER, null)
                        if (preference.value != value) preference.displayValue { this.value = value }
                    }
                }
            }
            observeFolders()
        }
    }

    private fun addAccountMenu() {
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.account_settings_option, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                if (menuItem.itemId != R.id.delete_account) return false
                onDeleteAccount()
                return true
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    override fun onStart() {
        super.onStart()
        // FragmentManager can draw an arriving section before its enter animation allows RESUMED.
        publishVisibleTitle()
    }

    private fun publishVisibleTitle() {
        if (!isHidden && parentFragmentManager.findFragmentById(R.id.accountSettingsContainer) === this) {
            requireActivity().title = title
        }
    }

    override fun onResume() {
        super.onResume()
        // The retained overview is already STARTED when Back reveals it.
        publishVisibleTitle()
        // we might be returning from OpenPgpAppSelectDialog, make sure settings are up to date
        if (preferenceScreen.key == PREFERENCE_OPENPGP) {
            configureCryptoPreferences(getAccount())
        } else if (preferenceScreen.key == PREFERENCE_MAIN) {
            initializePrivacySettings(getAccount())
        }

        // Don't update the notification preferences when resuming after the user has selected a new notification sound
        // via NotificationSoundPreference. Otherwise we race the background thread and might read data from the old
        // NotificationChannel, overwriting the notification sound with the previous value.
        notificationSoundPreference?.let { notificationSoundPreference ->
            if (notificationSoundPreference.receivedActivityResultJustNow) {
                notificationSoundPreference.receivedActivityResultJustNow = false
            } else {
                accountManager.findById(accountId)?.let(::updateNotificationPreferences)
            }
        }
    }

    private fun initializeMainPreferences(account: LegacyAccount) {
        bindAccountAvatar(account)
        findPreference<Preference>(PREFERENCE_FOLDERS)?.onClick { showSettingsScreen(PREFERENCE_FOLDERS) }
        findPreference<Preference>(PREFERENCE_NOTIFICATION_STYLE)?.onClick {
            showSettingsScreen(PREFERENCE_NOTIFICATION_STYLE)
        }
        findPreference<Preference>(PREFERENCE_OPENPGP)?.onClick { showSettingsScreen(PREFERENCE_OPENPGP) }
        findPreference<Preference>(PREFERENCE_MANAGE_FOLDERS)?.onClick {
            ManageFoldersActivity.launch(requireActivity(), accountId)
        }
        findPreference<Preference>(PREFERENCE_FETCHING_MAIL)?.onClick {
            FeatureLauncherActivity.launch(
                context = requireActivity(),
                target = FeatureLauncherTarget.AccountFetchingMailSettings(accountId),
            )
        }
        findPreference<Preference>(PREFERENCE_SENDING_MAIL)?.onClick {
            FeatureLauncherActivity.launch(
                context = requireActivity(),
                target = FeatureLauncherTarget.AccountSendingMailSettings(accountId),
            )
        }
    }

    private fun showSettingsScreen(key: String) {
        (requireActivity() as AccountSettingsActivity).showSettingsScreen(this, key)
    }

    private fun bindOverview(account: LegacyAccount) {
        bindAccountAvatar(account)
        findPreference<AccountNamePreference>("account_description")?.let {
            if (it.text != account.profile.name) it.displayValue { text = account.profile.name }
        }
        fun bindSwitch(key: String, checked: Boolean) {
            findPreference<TwoStatePreference>(key)?.let {
                if (it.isChecked != checked) it.displayValue { isChecked = checked }
            }
        }
        bindSwitch("account_hide_mail_client", account.isHideUserAgent)
        bindSwitch("account_hide_timezone", account.isHideTimeZone)
    }

    private fun bindOverviewChoices(anchor: View, owner: LifecycleOwner) {
        val preferences = overviewChoices.mapNotNull { (field, preference) ->
            preference?.let { field to it }
        }.toMap()
        val pending = mutableSetOf<AccountOverviewChoiceField>()
        var storedChoices: AccountOverviewChoices? = null
        fun bind(field: AccountOverviewChoiceField, preference: ReverbDropdownPreference) {
            val stored = storedChoices?.get(field)
            if (stored != null && preference.value != stored.value) {
                preference.displayValue { value = stored.value }
            }
            preference.boundChoiceVersion = stored?.takeUnless { field in pending }
        }
        fun canInteract() = view === anchor && anchor.isAttachedToWindow && anchor.isShown &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        for ((field, preference) in preferences) {
            var failureNotice: NativeNotice? = null
            var latestAttempt: Any? = null
            fun write(displayed: AccountOverviewChoice, value: String) {
                if (!canInteract() || preference.boundChoiceVersion !== displayed || value == displayed.value ||
                    !pending.add(field)
                ) return
                failureNotice?.dismiss()
                failureNotice = null
                val attempt = Any()
                latestAttempt = attempt
                bind(field, preference)
                dataStore.saveOverviewChoiceInBackground(field, displayed, value) { result ->
                    owner.lifecycleScope.launch {
                        pending.remove(field)
                        if (view !== anchor || latestAttempt !== attempt) return@launch
                        bind(field, preference)
                        if (!canInteract()) return@launch
                        when (result) {
                            OverviewChoiceSaveResult.SAVED, OverviewChoiceSaveResult.CANCELLED -> Unit
                            OverviewChoiceSaveResult.STALE -> NativeNotice.make(
                                anchor, R.string.account_overview_choice_stale, NativeNotice.LENGTH_LONG,
                            ).show()
                            OverviewChoiceSaveResult.FAILED -> if (preference.boundChoiceVersion === displayed) {
                                failureNotice = NativeNotice.make(
                                    anchor, R.string.account_overview_choice_failed, NativeNotice.LENGTH_LONG,
                                ).setAction(R.string.account_overview_choice_retry) {
                                    if (latestAttempt === attempt) write(displayed, value)
                                }.also { it.show() }
                            }
                        }
                    }
                }
            }
            preference.onBoundChoice = { revision, value ->
                (revision as? AccountOverviewChoice)?.let { write(it, value) }
            }
            bind(field, preference)
        }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                accountManager.observeOverviewChoices(accountId).collect { choices ->
                    storedChoices = choices
                    for ((field, preference) in preferences) bind(field, preference)
                }
            }
        }
    }

    // AndroidX preference setters also persist. An observed account is a display update.
    private inline fun <T : Preference> T.displayValue(bind: T.() -> Unit) {
        val persistent = isPersistent
        isPersistent = false
        try {
            bind()
        } finally {
            isPersistent = persistent
        }
    }

    private fun bindAccountAvatar(account: LegacyAccount) {
        findPreference<AccountAvatarPreference>(PREFERENCE_GENERAL)?.bindAvatar(
            avatar = avatarDataMapper.toDomain(account.profile.avatar),
            color = account.profile.color,
        )
    }

    private fun initializePrivacySettings(account: LegacyAccount) {
        findPreference<Preference>("account_client_identity")?.apply {
            summary = getString(
                when (account.incomingServerSettings.clientIdPresetKey) {
                    ClientIdPresets.EMAIL_DESKTOP.key -> R.string.global_settings_privacy_client_id_preset_email_desktop
                    ClientIdPresets.CUSTOM_KEY -> R.string.account_settings_client_identity_custom
                    null, "", ClientIdPresets.DEFAULT_KEY, ClientIdPresets.EMAIL_MOBILE.key ->
                        R.string.global_settings_privacy_client_id_preset_email_mobile
                    else -> R.string.account_settings_client_identity_unknown
                },
            )
            onClick {
                // Keep profile edits in the existing flow, including custom OAuth registration and token invalidation.
                FeatureLauncherActivity.launch(
                    context = requireActivity(),
                    target = FeatureLauncherTarget.AccountClientIdentity(accountId),
                )
            }
        }
    }

    private fun initializeNotifications(account: LegacyAccount) {
        val notify = findPreference<TwoStatePreference>(PREFERENCE_NOTIFY_NEW_MAIL)
        if (notify != null) {
            setNotificationDetailsVisible(notify.isChecked)
            notify.setOnPreferenceChangeListener { _, newValue ->
                setNotificationDetailsVisible(newValue == true)
                true
            }
        }

        if (!vibrator.hasVibrator) {
            findPreference<Preference>(PREFERENCE_NOTIFICATION_VIBRATION)?.remove()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            findPreference<NotificationSoundPreference>(PREFERENCE_NOTIFICATION_SOUND)?.let { preference ->
                notificationSoundPreference = preference
            }

            findPreference<ListPreference>(PREFERENCE_NOTIFICATION_LIGHT)?.let { preference ->
                notificationLightPreference = preference
            }

            findPreference<VibrationPreference>(PREFERENCE_NOTIFICATION_VIBRATION)?.let { preference ->
                notificationVibrationPreference = preference
            }

            findPreference<NotificationsPreference>(PREFERENCE_NOTIFICATION_SETTINGS_MESSAGES)?.let {
                it.notificationChannelIdProvider = {
                    notificationChannelManager.getCurrentChannelIdFor(account.id, ChannelType.MESSAGES)
                }
            }

            findPreference<NotificationsPreference>(PREFERENCE_NOTIFICATION_SETTINGS_MISCELLANEOUS)?.let {
                it.notificationChannelIdProvider = {
                    notificationChannelManager.getCurrentChannelIdFor(account.id, ChannelType.MISCELLANEOUS)
                }
            }

        } else {
            findPreference<PreferenceCategory>(PREFERENCE_NOTIFICATION_CHANNELS).remove()
        }
    }

    private fun setNotificationDetailsVisible(visible: Boolean) {
        listOf(
            PREFERENCE_NOTIFY_SELF,
            PREFERENCE_NOTIFY_CONTACTS_ONLY,
            PREFERENCE_IGNORE_CHAT_MESSAGES,
            PREFERENCE_NOTIFICATION_SOUND,
            PREFERENCE_NOTIFICATION_VIBRATION,
            PREFERENCE_NOTIFICATION_LIGHT,
        ).forEach { key ->
            findPreference<Preference>(key)?.isVisible = visible
        }
    }

    @SuppressLint("NewApi")
    private fun updateNotificationPreferences(account: LegacyAccount) {
        val settings = dataStore.bindNotificationChannel(
            account, notificationSettingsUpdater.updateNotificationSettings(account),
        )

        notificationLightPreference?.apply {
            // ListPreference's setter also persists. The OS projection here is only a display bind.
            val wasPersistent = isPersistent
            isPersistent = false
            try {
                value = settings.light.name
            } finally {
                isPersistent = wasPersistent
            }
        }

        notificationVibrationPreference?.bindVibration(
            isVibrationEnabled = settings.vibration.isEnabled,
            vibratePattern = settings.vibration.pattern,
            vibrationTimes = settings.vibration.repeatCount,
        )
    }

    private fun configureCryptoPreferences(account: LegacyAccount) {
        var pgpProviderName: String? = null
        var pgpProvider = account.openPgpProvider
        if (pgpProvider != null) {
            pgpProviderName = getOpenPgpProviderName(pgpProvider)
            if (pgpProviderName == null) {
                pendingMissingProviderNotice = true
                view?.let(::showMissingProviderNotice)

                pgpProvider = null
                removeOpenPgpProvider(account.id)
            }
        }

        configureEnablePgpSupport(account, pgpProvider != null, pgpProviderName)
        configurePgpKey(account, pgpProvider)
        configureAutocryptTransfer(account.id)
    }

    private fun showMissingProviderNotice(anchor: View) {
        if (!pendingMissingProviderNotice) return
        anchor.post {
            if (anchor.isAttachedToWindow && pendingMissingProviderNotice) {
                pendingMissingProviderNotice = false
                NativeNotice.make(anchor, R.string.account_settings_openpgp_missing, NativeNotice.LENGTH_LONG).show()
            }
        }
    }

    private fun getOpenPgpProviderName(pgpProvider: String?): String? {
        val packageManager = requireActivity().packageManager
        return OpenPgpProviderUtil.getOpenPgpProviderName(packageManager, pgpProvider)
    }

    private fun configureEnablePgpSupport(
        account: LegacyAccount,
        isPgpConfigured: Boolean,
        pgpProviderName: String?,
    ) {
        (findPreference<Preference>(PREFERENCE_OPENPGP_ENABLE) as TwoStatePreference).apply {
            if (!isPgpConfigured) {
                isChecked = false
                setSummary(R.string.account_settings_crypto_summary_off)
                oneTimeClickListener(clickHandled = false) {
                    val context = requireContext().applicationContext
                    val openPgpProviderPackages = OpenPgpAppSelectDialog.eligibleProviderPackages(context)
                    if (openPgpProviderPackages.size == 1) {
                        setOpenPgpProvider(account.id, openPgpProviderPackages[0])
                        accountManager.findById(account.id)?.let(::configureCryptoPreferences)
                    } else {
                        summary = getString(R.string.account_settings_crypto_summary_config)
                        OpenPgpAppSelectDialog.startOpenPgpChooserActivity(requireActivity(), account)
                    }
                }
            } else {
                isChecked = true
                summary = getString(R.string.account_settings_crypto_summary_on, pgpProviderName)
                oneTimeClickListener {
                    removeOpenPgpProvider(account.id)
                    accountManager.findById(account.id)?.let(::configureCryptoPreferences)
                }
            }
        }
    }

    private fun configurePgpKey(account: LegacyAccount, pgpProvider: String?) {
        (findPreference<Preference>(PREFERENCE_OPENPGP_KEY) as OpenPgpKeyPreference).apply {
            value = account.openPgpKey
            setOpenPgpProvider(openPgpApiManager, pgpProvider)
            setIntentSenderFragment(this@AccountSettingsFragment)
            setDefaultUserId(OpenPgpApiHelper.buildUserId(account.getIdentity(0)))
            setShowAutocryptHint(true)
        }
    }

    private fun configureAutocryptTransfer(accountId: AccountId) {
        findPreference<Preference>(PREFERENCE_AUTOCRYPT_TRANSFER)!!.onClick {
            val intent = AutocryptKeyTransferActivity.createIntent(requireContext(), accountId.toString())
            startActivity(intent)
        }
    }

    private fun initializeFolderSettings(accountId: AccountId) {
        if (!messagingController.supportsFolderSubscriptions(accountId)) {
            findPreference<Preference>(PREFERENCE_SUBSCRIBED_FOLDERS_ONLY).remove()
        }

        if (!messagingController.isMoveCapable(accountId)) {
            findPreference<Preference>(PREFERENCE_ARCHIVE_FOLDER).remove()
            findPreference<Preference>(PREFERENCE_DRAFTS_FOLDER).remove()
            findPreference<Preference>(PREFERENCE_SENT_FOLDER).remove()
            findPreference<Preference>(PREFERENCE_SPAM_FOLDER).remove()
            findPreference<Preference>(PREFERENCE_TRASH_FOLDER).remove()
        }

        preferenceScreen.addPreference(ReverbActionPreference(requireContext()).apply {
            key = PREFERENCE_RETRY_FOLDERS
            order = -1
            isPersistent = false
            isVisible = false
            setTitle(R.string.special_folders_retry)
            setIcon(Icons.Outlined.Sync)
            onClick { viewModel.retryFolders(accountId) }
        })
    }

    private fun observeFolders() {
        val state = viewModel.openFolders(accountId)
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                state.collect { loadState ->
                    val failed = loadState == RemoteFolderLoadState.Failed
                    updateFolderRetryVisibility(failed)
                    findPreference<FolderListPreference>(PREFERENCE_AUTO_SELECT_FOLDER)?.setFolderLoadFailed(failed)
                    for ((key, type) in SPECIAL_FOLDER_PREFERENCES) {
                        val preference = findPreference<FolderListPreference>(key) ?: continue
                        preference.setFolderLoadFailed(failed)
                        if (loadState is RemoteFolderLoadState.Loaded) {
                            setFolders(key, loadState.info, type)
                        }
                    }
                    if (loadState is RemoteFolderLoadState.Loaded) {
                        setFolders(PREFERENCE_AUTO_SELECT_FOLDER, loadState.info.folders)
                    }
                }
            }
        }
    }

    private fun updateFolderRetryVisibility(visible: Boolean) {
        val retry = findPreference<Preference>(PREFERENCE_RETRY_FOLDERS) ?: return
        if (retry.isVisible == visible) return
        keepTopOnRetryInsert = if (visible) preserveFolderRetryTop() else null
        retry.isVisible = visible
    }

    private fun preserveFolderRetryTop(): (() -> Unit)? {
        val list = listView
        fun isIdleAndVisible() = list.isAttachedToWindow && list.isShown &&
            list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.isComputingLayout
        if (!isIdleAndVisible() || !list.isLaidOut || list.isLayoutRequested || list.canScrollVertically(-1)) return null

        val layout = list.layoutManager as? LinearLayoutManager ?: return null
        val adapter = list.adapter ?: return null
        val firstHolder = list.findViewHolderForAdapterPosition(0) ?: return null
        val firstId = firstHolder.itemId
        if (firstId == RecyclerView.NO_ID) return null
        val first = firstHolder.itemView
        val params = first.layoutParams as RecyclerView.LayoutParams
        val top = list.paddingTop
        fun firstStart() = layout.getDecoratedTop(first) - params.topMargin
        if (firstStart() != top) return null

        val owner = viewLifecycleOwner
        return keepTop@{
            // PreferenceGroupAdapter inserts on a later main-loop turn. A user can scroll in between.
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !isIdleAndVisible() ||
                layout !== list.layoutManager || adapter !== list.adapter || first.parent !== list ||
                firstHolder.itemId != firstId || list.paddingTop != top || firstStart() != top
            ) return@keepTop
            // The adapter already has Retry at zero. Anchor its next layout before the old row is restored.
            layout.scrollToPositionWithOffset(0, 0)
        }
    }

    private fun setFolders(preferenceKey: String, folders: List<RemoteFolder>) {
        val folderListPreference = findPreference(preferenceKey) as? FolderListPreference ?: return
        folderListPreference.setFolders(folders)
    }

    private fun setFolders(preferenceKey: String, remoteFolderInfo: RemoteFolderInfo, type: FolderType?) {
        val folderListPreference = findPreference(preferenceKey) as? FolderListPreference ?: return

        val automaticFolder = remoteFolderInfo.automaticSpecialFolders[type]
        folderListPreference.setFolders(remoteFolderInfo.folders, automaticFolder)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val openPgpKeyPreference = findPreference(PREFERENCE_OPENPGP_KEY) as? OpenPgpKeyPreference
        if (openPgpKeyPreference?.handleOnActivityResult(requestCode, resultCode, data) == true) {
            return
        }
        if (requestCode == REQUEST_CODE_RINGTONE) {
            findPreference<NotificationSoundPreference>(PREFERENCE_NOTIFICATION_SOUND)?.let {
                it.onActivityResult(requestCode, resultCode, data)
                return
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun getAccount(): LegacyAccount {
        return viewModel.getAccountBlocking(accountId)
    }

    private fun onDeleteAccount() {
        if (parentFragmentManager.findFragmentByTag(TAG_DELETE_ACCOUNT_CONFIRMATION) != null) return
        val dialogFragment = ConfirmationDialogFragment.newDestructiveInstance(
            DIALOG_DELETE_ACCOUNT,
            getString(R.string.account_delete_dlg_title),
            getString(R.string.account_delete_dlg_instructions_fmt, getAccount().profile.name, appNameProvider.appName),
            getString(BaseR.string.okay_action),
            getString(BaseR.string.cancel_action),
        )
        dialogFragment.setTargetFragment(this, REQUEST_DELETE_ACCOUNT)
        dialogFragment.show(parentFragmentManager, TAG_DELETE_ACCOUNT_CONFIRMATION)
    }

    override fun doPositiveClick(dialogId: Int) {
        if (dialogId != DIALOG_DELETE_ACCOUNT) return
        closeAccountSettings()
        accountRemover.removeAccountAsync(accountId)
    }

    override fun doNegativeClick(dialogId: Int) = Unit

    override fun dialogCancelled(dialogId: Int) = Unit

    private fun closeAccountSettings() {
        requireActivity().finish()
    }

    private fun setOpenPgpProvider(accountId: AccountId, openPgpProviderPackage: String) {
        accountManager.updateSync(accountId) { account -> account.copy(openPgpProvider = openPgpProviderPackage) }
    }

    private fun removeOpenPgpProvider(accountId: AccountId) {
        accountManager.updateSync(accountId) { account ->
            account.copy(
                openPgpProvider = null,
                openPgpKey = NO_OPENPGP_KEY,
            )
        }
    }

    companion object {
        internal const val PREFERENCE_OPENPGP = "openpgp"
        private const val ARG_ACCOUNT_UUID = "accountUuid"
        internal const val PREFERENCE_MAIN = "main"
        private const val PREFERENCE_GENERAL = "general"
        private const val PREFERENCE_SHOW_PICTURES = "show_pictures_enum"
        private const val PREFERENCE_REMOTE_SEARCH_LIMIT = "account_remote_search_num_results"

        private const val PREFERENCE_FETCHING_MAIL = "fetching_mail"
        private const val PREFERENCE_SENDING_MAIL = "composing"
        private const val PREFERENCE_MANAGE_FOLDERS = "manage_folders"
        private const val PREFERENCE_NOTIFY_NEW_MAIL = "account_notify"
        private const val PREFERENCE_NOTIFY_SELF = "account_notify_self"
        private const val PREFERENCE_NOTIFY_CONTACTS_ONLY = "account_notify_contacts_mail_only"
        private const val PREFERENCE_IGNORE_CHAT_MESSAGES = "ignore_chat_messages"
        private const val PREFERENCE_OPENPGP_ENABLE = "openpgp_provider"
        private const val PREFERENCE_OPENPGP_KEY = "openpgp_key"
        private const val PREFERENCE_AUTOCRYPT_TRANSFER = "autocrypt_transfer"
        private const val PREFERENCE_AUTO_SELECT_FOLDER = "auto_select_folder"
        private const val PREFERENCE_RETRY_FOLDERS = "retry_special_folders"
        private const val PREFERENCE_SUBSCRIBED_FOLDERS_ONLY = "subscribed_folders_only"
        private const val PREFERENCE_ARCHIVE_FOLDER = "archive_folder"
        private const val PREFERENCE_DRAFTS_FOLDER = "drafts_folder"
        private const val PREFERENCE_SENT_FOLDER = "sent_folder"
        private const val PREFERENCE_SPAM_FOLDER = "spam_folder"
        private const val PREFERENCE_TRASH_FOLDER = "trash_folder"
        private val SPECIAL_FOLDER_PREFERENCES = mapOf(
            PREFERENCE_ARCHIVE_FOLDER to FolderType.ARCHIVE,
            PREFERENCE_DRAFTS_FOLDER to FolderType.DRAFTS,
            PREFERENCE_SENT_FOLDER to FolderType.SENT,
            PREFERENCE_SPAM_FOLDER to FolderType.SPAM,
            PREFERENCE_TRASH_FOLDER to FolderType.TRASH,
        )
        private const val PREFERENCE_NOTIFICATION_SOUND = "account_ringtone"
        private const val PREFERENCE_NOTIFICATION_LIGHT = "notification_light"
        private const val PREFERENCE_NOTIFICATION_VIBRATION = "account_combined_vibration"
        private const val PREFERENCE_NOTIFICATION_CHANNELS = "notification_channels"
        private const val PREFERENCE_NOTIFICATION_SETTINGS_MESSAGES = "open_notification_settings_messages"
        private const val PREFERENCE_NOTIFICATION_SETTINGS_MISCELLANEOUS = "open_notification_settings_miscellaneous"

        private const val DIALOG_DELETE_ACCOUNT = 1
        private const val REQUEST_DELETE_ACCOUNT = 1
        private const val TAG_DELETE_ACCOUNT_CONFIRMATION = "delete_account_confirmation"
        private const val PREFERENCE_DIALOG_TAG = "account_preference_dialog"

        // Public destinations retained for native notification and folder settings routes.
        const val PREFERENCE_NOTIFICATION_STYLE = "notifications"
        const val PREFERENCE_FOLDERS = "folders"

        fun create(accountUuid: String, rootKey: String?) = AccountSettingsFragment().withArguments {
            putString(ARG_ACCOUNT_UUID, accountUuid)
            putString(ARG_PREFERENCE_ROOT, rootKey)
        }
    }
}
