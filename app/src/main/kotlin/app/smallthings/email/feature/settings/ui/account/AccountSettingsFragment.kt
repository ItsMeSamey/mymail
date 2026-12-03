package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.clientProfileLabel
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.offeredClientProfiles
import app.smallthings.email.core.common.mail.Protocols
import android.animation.ValueAnimator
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
import androidx.core.app.NotificationManagerCompat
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
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.endtoend.AutocryptKeyTransferActivity
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersFragment
import app.smallthings.email.legacy.ui.settings.onClick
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
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.Event as FetchEvent
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsOptionsMapper
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.core.parameter.parametersOf
import org.openintents.openpgp.OpenPgpApiManager
import org.openintents.openpgp.util.OpenPgpKeyPreference
import org.openintents.openpgp.util.OpenPgpProviderUtil
import app.smallthings.email.android.R as BaseR

open class AccountSettingsFragment : PreferenceFragmentCompat(), ConfirmationDialogFragmentListener {
    private val viewModel: AccountSettingsViewModel by activityViewModel()
    private val polling: FetchingMailSettingsViewModel by viewModel { parametersOf(accountId) }
    private val pollingOptions: FetchingMailSettingsOptionsMapper by inject()
    private val dataStoreFactory: AccountSettingsDataStoreFactory by inject()
    private val openPgpApiManager: OpenPgpApiManager by inject { parametersOf(this) }
    private val messagingController: MessagingController by inject()
    private val accountRemover: BackgroundAccountRemover by inject()
    private val appNameProvider: AppNameProvider by inject()

    private val accountManager: LegacyAccountManager by inject()
    private val avatarDataMapper: AvatarDataMapper by inject()
    private val avatarEditor: AccountAvatarEditor by inject()

    private lateinit var dataStore: AccountSettingsDataStore

    private var dropdowns: ReverbDropdownOwner? = null
    private var keepTopOnRetryInsert: (() -> Unit)? = null
    private var pendingMissingProviderNotice = false
    private var boundCryptoProvider: String? = null
    private var observedKey: Pair<String?, Long>? = null
    private val overviewChoices
        get() = mapOf(
            AccountOverviewChoiceField.SHOW_PICTURES to
                findPreference<ReverbDropdownPreference>(PREFERENCE_SHOW_PICTURES),
            AccountOverviewChoiceField.REMOTE_SEARCH_LIMIT to
                findPreference<ReverbDropdownPreference>(PREFERENCE_REMOTE_SEARCH_LIMIT),
        )

    private val accountId: AccountId by lazy {
        checkNotNull(
            (arguments?.getString(ARG_ACCOUNT_UUID) ?: arguments?.getString(ManageFoldersFragment.EXTRA_ACCOUNT))?.let { AccountIdFactory.of(it) },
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
            else -> R.xml.account_settings
        }
        setPreferencesFromResource(resource, null)
        title = preferenceScreen.title

        when (preferenceScreen.key) {
            PREFERENCE_FOLDERS -> initializeFolderSettings(account.id)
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

    private fun ownsSection() = (activity as? AccountSettingsActivity)?.ownsSection(this) != false

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (!ownsSection()) return
        val fragment = when (preference) {
            is AutocryptPreferEncryptPreference -> AutocryptPreferEncryptDialogFragment()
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
        dropdowns = ReverbDropdownOwner(view) { ownsSection() && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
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
            if (savedInstanceState == null) {
                when (arguments?.getString(ARG_PREFERENCE_ROOT)) {
                    PREFERENCE_OPENPGP -> scrollToPreference(PREFERENCE_OPENPGP_ENABLE)
                    PREFERENCE_NOTIFICATION_STYLE -> scrollToPreference(PREFERENCE_NOTIFY_NEW_MAIL)
                }
            }
            bindOverviewChoices(view, owner)
            bindPolling(owner)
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
        if (preferenceScreen.key == PREFERENCE_FOLDERS) observeFolders()
    }

    private fun addAccountMenu() {
        requireActivity().addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                if (ownsSection()) menuInflater.inflate(R.menu.account_settings_option, menu)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                if (!ownsSection() || menuItem.itemId != R.id.delete_account) return false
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
        if (ownsSection() && !isHidden && parentFragmentManager.findFragmentById(R.id.accountSettingsContainer) === this) {
            requireActivity().title = title
        }
    }

    override fun onResume() {
        super.onResume()
        activateVisibleSettings()
    }

    internal fun activateVisibleSettings() {
        if (!ownsSection()) return
        // The retained overview is already STARTED when Back reveals it.
        publishVisibleTitle()
        // we might be returning from OpenPgpAppSelectDialog, make sure settings are up to date
        if (preferenceScreen.key == PREFERENCE_MAIN) {
            configureCryptoPreferences(getAccount())
            updateNotificationWarning(getAccount().isNotifyNewMail)
        }
    }

    private fun initializeMainPreferences(account: LegacyAccount) {
        bindAccountAvatar(account)
        findPreference<Preference>(PREFERENCE_FOLDERS)?.onClick {
            (requireActivity() as AccountSettingsActivity).showSettingsScreen(this, PREFERENCE_FOLDERS)
        }
        findPreference<TwoStatePreference>(PREFERENCE_NOTIFY_NEW_MAIL)?.setOnPreferenceChangeListener { _, value ->
            findPreference<Preference>(PREFERENCE_NOTIFY_SELF)?.isVisible = value == true
            updateNotificationWarning(value == true)
            true
        }
        val destinations = mapOf(
            "composition_defaults" to FeatureLauncherTarget.AccountCompositionSettings(accountId.toString()),
            "manage_identities" to FeatureLauncherTarget.AccountManageIdentities(accountId.toString()),
            "incoming_server" to FeatureLauncherTarget.AccountEditIncomingSettings(accountId),
            "outgoing_server" to FeatureLauncherTarget.AccountEditOutgoingSettings(accountId),
        )
        for ((key, target) in destinations) {
            findPreference<Preference>(key)?.onClick { FeatureLauncherActivity.launch(requireActivity(), target) }
        }
    }

    private fun updateNotificationWarning(notify: Boolean) {
        findPreference<Preference>("system_notifications_disabled")?.isVisible =
            notify && !NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()
    }

    private fun bindPolling(owner: LifecycleOwner) {
        val choice = requireNotNull(findPreference<ListPreference>("account_check_frequency"))
        val retry = requireNotNull(findPreference<Preference>("retry_poll_scheduling"))
        val options = pollingOptions.folderPollFrequencyOptions()
        choice.entries = options.map { it.title() }.toTypedArray()
        choice.entryValues = options.map { it.id }.toTypedArray()
        choice.summaryProvider = Preference.SummaryProvider<ListPreference> { field ->
            field.entry ?: field.value?.toIntOrNull()?.let { minutes ->
                if (minutes <= 0) getString(R.string.account_settings_options_mail_check_frequency_never)
                else resources.getQuantityString(R.plurals.account_setup_options_email_check_frequency_minutes, minutes, minutes)
            }
        }
        choice.setOnPreferenceChangeListener { _, selected ->
            options.firstOrNull { it.id == selected }?.let { polling.event(FetchEvent.OnFolderPollFrequencyChange(it)) }
            false
        }
        retry.onClick { polling.event(FetchEvent.OnRetryPollScheduling) }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                polling.state.collect { state ->
                    val value = state.pendingPollFrequency?.toString() ?: dataStore.getString("account_check_frequency", null)
                    if (choice.value != value) choice.displayValue { this.value = value }
                    retry.isVisible = state.pendingPollFrequency != null
                }
            }
        }
    }

    private fun bindOverview(account: LegacyAccount) {
        bindAccountAvatar(account)
        if (observedKey != (account.openPgpProvider to account.openPgpKey)) configureCryptoPreferences(account)
        findPreference<AccountNamePreference>("account_description")?.let {
            if (it.text != account.profile.name) it.displayValue { text = account.profile.name }
        }
        fun bindSwitch(key: String, checked: Boolean) {
            findPreference<TwoStatePreference>(key)?.let {
                if (it.isChecked != checked) it.displayValue { isChecked = checked }
            }
        }
        val interval = polling.state.value.pendingPollFrequency ?: account.automaticCheckIntervalMinutes
        findPreference<ListPreference>("account_check_frequency")?.let {
            if (it.value != interval.toString()) it.displayValue { value = interval.toString() }
        }
        findPreference<ListPreference>("quote_style")?.let {
            if (it.value != account.quoteStyle.name) it.displayValue { value = account.quoteStyle.name }
        }
        bindSwitch(PREFERENCE_NOTIFY_NEW_MAIL, account.isNotifyNewMail)
        bindSwitch(PREFERENCE_NOTIFY_SELF, account.isNotifySelfNewMail)
        findPreference<Preference>(PREFERENCE_NOTIFY_SELF)?.isVisible = account.isNotifyNewMail
        updateNotificationWarning(account.isNotifyNewMail)
        bindSwitch("send_client_info", account.isSendClientInfoEnabled && !account.isHideUserAgent)
        bindSwitch("account_hide_mail_client", account.isHideUserAgent)
        initializePrivacySettings(account)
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
        fun canInteract() = ownsSection() && view === anchor && anchor.isAttachedToWindow && anchor.isShown &&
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
        val imap = account.incomingServerSettings.type == Protocols.IMAP
        findPreference<TwoStatePreference>("send_client_info")?.apply {
            isVisible = imap
            isEnabled = !account.isHideUserAgent
            summary = if (account.isHideUserAgent) getString(R.string.account_identity_hidden) else null
        }
        val settings = account.incomingServerSettings
        val current = when (val key = settings.clientIdPresetKey) {
            null, "", ClientIdPresets.DEFAULT_KEY -> ClientIdPresets.EMAIL_MOBILE.key
            else -> key
        }
        val enabled = !imap || account.isSendClientInfoEnabled && !account.isHideUserAgent
        val target = FeatureLauncherTarget.AccountClientIdentity(accountId)
        findPreference<ReverbDropdownPreference>("account_client_identity")?.apply {
            isVisible = enabled
            val options = offeredClientProfiles(settings.host)
            entries = options.map { clientProfileLabel(requireContext(), it) }.toTypedArray()
            entryValues = options.toTypedArray()
            summary = if (current in options) null else clientProfileLabel(requireContext(), current)
            value = current
            setOnPreferenceChangeListener { _, selected ->
                if (selected is String && selected in options) {
                    FeatureLauncherActivity.reviewClientProfile(requireActivity(), target, selected)
                }
                false
            }
        }
        findPreference<Preference>("edit_custom_client")?.apply {
            isVisible = enabled && current == ClientIdPresets.CUSTOM_KEY
            onClick { FeatureLauncherActivity.launch(requireActivity(), target) }
        }
    }

    private fun configureCryptoPreferences(account: LegacyAccount) {
        observedKey = account.openPgpProvider to account.openPgpKey
        var pgpProviderName: String? = null
        var pgpProvider = account.openPgpProvider
        pendingMissingProviderNotice = false
        if (pgpProvider != null) {
            pgpProviderName = getOpenPgpProviderName(pgpProvider)
            if (pgpProviderName == null) {
                pendingMissingProviderNotice = true
                view?.let(::showMissingProviderNotice)

                pgpProvider = null
            }
        }

        configureEnablePgpSupport(account, pgpProvider != null, pgpProviderName)
        listOf(
            "autocrypt_prefer_encrypt", "openpgp_hide_sign_only",
            "openpgp_encrypt_subject", "openpgp_encrypt_all_drafts", PREFERENCE_AUTOCRYPT_TRANSFER,
        ).forEach { findPreference<Preference>(it)?.isVisible = pgpProvider != null && account.openPgpKey != NO_OPENPGP_KEY }
        findPreference<Preference>(PREFERENCE_OPENPGP_KEY)?.isVisible = pgpProvider != null
        if (pgpProvider != null || boundCryptoProvider != null) {
            configurePgpKey(account, pgpProvider)
        }
        boundCryptoProvider = pgpProvider
        configureAutocryptTransfer(account.id)
    }

    private fun showMissingProviderNotice(anchor: View) {
        if (!pendingMissingProviderNotice) return
        anchor.post {
            if (ownsSection() && anchor.isAttachedToWindow && pendingMissingProviderNotice) {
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
        val toggle = requireNotNull(findPreference<TwoStatePreference>(PREFERENCE_OPENPGP_ENABLE))
        toggle.displayValue { isChecked = isPgpConfigured }
        toggle.summary = pgpProviderName
        toggle.setOnPreferenceChangeListener { _, enabled ->
            if (enabled == true) {
                val packages = OpenPgpAppSelectDialog.eligibleProviderPackages(requireContext().applicationContext)
                if (packages.size == 1) {
                    setOpenPgpProvider(account.id, packages.single())
                } else {
                    OpenPgpAppSelectDialog.startOpenPgpChooserActivity(requireActivity(), account)
                }
            } else {
                removeOpenPgpProvider(account.id)
            }
            accountManager.findById(account.id)?.let(::configureCryptoPreferences)
            false
        }
    }

    private fun configurePgpKey(account: LegacyAccount, pgpProvider: String?) {
        (findPreference<Preference>(PREFERENCE_OPENPGP_KEY) as OpenPgpKeyPreference).apply {
            if (value != account.openPgpKey) displayValue { value = account.openPgpKey }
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
        val owner = viewLifecycleOwner
        var refreshTime = getAccount().lastFolderListRefreshTime
        val state = viewModel.openFolders(accountId)
        val roles = SPECIAL_FOLDER_PREFERENCES + (PREFERENCE_AUTO_SELECT_FOLDER to null)
        viewModel.getAccount(accountId).observe(owner) { account ->
            if (account == null || account.id != accountId) return@observe
            dataStore.bindOverview(account)
            if (account.lastFolderListRefreshTime != refreshTime) {
                refreshTime = account.lastFolderListRefreshTime
                viewModel.openFolders(accountId)
            }
            for (key in roles.keys) {
                val preference = findPreference<FolderListPreference>(key) ?: continue
                val value = dataStore.getString(key, null)
                if (preference.value != value) preference.displayValue { this.value = value }
            }
        }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                state.collect { loadState ->
                    val failed = loadState == RemoteFolderLoadState.Failed
                    updateFolderRetryVisibility(failed)
                    for ((key, role) in roles) {
                        val preference = findPreference<FolderListPreference>(key) ?: continue
                        preference.setFolderLoadFailed(failed)
                        when (loadState) {
                            RemoteFolderLoadState.Loading -> preference.isEnabled = false
                            RemoteFolderLoadState.Failed -> Unit
                            is RemoteFolderLoadState.Loaded -> {
                                if (role == null) preference.setFolders(loadState.info.folders)
                                else preference.setFolders(loadState.info.folders, loadState.info.automaticSpecialFolders[role])
                            }
                        }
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val openPgpKeyPreference = findPreference(PREFERENCE_OPENPGP_KEY) as? OpenPgpKeyPreference
        if (openPgpKeyPreference?.handleOnActivityResult(requestCode, resultCode, data) == true) {
            return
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

        private const val PREFERENCE_NOTIFY_NEW_MAIL = "account_notify"
        private const val PREFERENCE_NOTIFY_SELF = "account_notify_self"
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
