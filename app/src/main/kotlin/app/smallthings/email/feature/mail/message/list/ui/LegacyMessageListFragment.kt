package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.ui.messageview.PressedReaderDocument
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPool
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import kotlinx.coroutines.Deferred
import app.smallthings.email.legacy.controller.IncomingMailboxScope
import app.smallthings.email.legacy.ui.messageview.ReaderColorChoices
import android.app.SearchManager
import android.content.Context
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.ImageView
import org.smallthingz.ui.MaterialActionButton
import app.smallthings.email.feature.mail.message.list.internal.ui.component.listDp
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeTextInk
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import androidx.appcompat.view.ActionMode
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.ui.messagelist.InboxPendingActions.Kind as PendingActionKind
import app.smallthings.email.legacy.ui.messagelist.InboxRefiling.Operation as FolderOperation
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import androidx.recyclerview.widget.LinearLayoutManager
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.activity.FolderInfoHolder
import app.smallthings.email.legacy.activity.MessageSearchActivity
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.backend.api.SearchPage
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.controller.InboxSyncPaint
import app.smallthings.email.legacy.controller.InboxSyncStatus
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.controller.HomeMailSynchronizer
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.search.getLegacyAccounts
import app.smallthings.email.legacy.search.isNewMessages
import app.smallthings.email.legacy.search.isUnified
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.search.unifiedFolderRole
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderResultContract
import app.smallthings.email.legacy.ui.choosefolder.ListFolderChoiceContract
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentListener.Companion.MAX_PROGRESS
import app.smallthings.email.legacy.ui.messagelist.debug.AuthDebugActions
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.legacy.ui.messageview.LastSelectedFolderStore
import app.smallthings.email.legacy.ui.fab.NativeComposeButton
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.controller.UiDeleteRow
import android.widget.TextView
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import kotlin.time.ExperimentalTime
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.network.ConnectivityManager
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipePolicy
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.SentFolderNotFoundNotification
import app.smallthings.email.feature.notification.api.ui.NativeInAppNotificationHost
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentActionListener
import app.smallthings.email.feature.notification.api.ui.dialog.ErrorNotificationsDialogFragmentFactory
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag
import app.smallthings.email.feature.notification.api.ui.host.visual.SnackbarVisual
import app.smallthings.email.feature.notification.api.ui.style.SnackbarDuration
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.serialization.LocalMessageSearchSerializer
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import app.smallthings.email.android.R as MessageListApiR

const val MINIMUM_CLICK_INTERVAL = 200L

private const val TAG = "BaseMessageListFragment"

@Suppress(
    "LargeClass",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "TooGenericExceptionThrown",
    "SwallowedException",
    "ReturnCount",
    "ForbiddenComment",
)
open class LegacyMessageListFragment :
    Fragment(),
    ConfirmationDialogFragmentListener,
    MessageListItemActionListener,
    ErrorNotificationsDialogFragmentActionListener {
    val logTag: String = TAG

    val legacyViewModel: MessageListViewModel by viewModel()

    private val generalSettingsManager: GeneralSettingsManager by inject()
    private val folderNameFormatter: FolderNameFormatter by inject { parametersOf(requireContext()) }
    private val messagingController: MessagingControllerWrapper by inject()
    private val homeMailSynchronizer: HomeMailSynchronizer by inject()
    private val accountManager: LegacyAccountManager by inject()
    private val lastSelectedFolderStore: LastSelectedFolderStore by inject()
    private val connectivityManager: ConnectivityManager by inject()
    private val localStoreProvider: LocalStoreProvider by inject()

    private val setupArchiveFolderDialogFragmentFactory: SetupArchiveFolderDialogFragmentFactory by inject()
    private val buildSwipeActions: DomainContract.UseCase.BuildSwipeActions by inject()
    private val featureFlagProvider: FeatureFlagProvider by inject()
    private val logger: Logger by inject()
    private val readerLoaderFactory: MessageLoaderHelperFactory by inject()
    private val pressedConfig: WebViewConfigProvider by inject()
    private val networkSettings: NetworkSettingsPreferenceManager by inject()
    private var folderProjections: FolderProjectionPreparation? = null
    private var pressedRenderer: PressedReaderDocument? = null
    private var pressedDocument: Pair<MessageReference, Deferred<Long?>>? = null
    private val authDebugActions: AuthDebugActions get() = get()
    private val errorNotificationsDialogFragmentFactory: ErrorNotificationsDialogFragmentFactory by inject()

    private val actionModeCallback = ActionModeCallback()

    private val relativeDateTimeFormatter: RelativeDateTimeFormatter by inject()

    private val chooseFolderForMoveLauncher: ActivityResultLauncher<ChooseFolderResultContract.Input> =
        registerForActivityResult(ListFolderChoiceContract(ChooseFolderActivity.Action.MOVE)) { result ->
            handleChooseFolderResult(result, FolderOperation.MOVE)
        }
    private val chooseFolderForCopyLauncher: ActivityResultLauncher<ChooseFolderResultContract.Input> =
        registerForActivityResult(ListFolderChoiceContract(ChooseFolderActivity.Action.COPY)) { result ->
            handleChooseFolderResult(result, FolderOperation.COPY)
        }

    private lateinit var fragmentListener: MessageListFragmentListener

    private var coordinatorLayout: CoordinatorLayout? = null
    private var recyclerView: RecyclerView? = null
    private var keyboardReaderOrigin: MessageReference? = null
    private var itemTouchHelper: InboxSwipeHost? = null
    private var remoteFolderTargets = emptyMap<AccountId, Long>()
    private var homeRefreshReceipt: ((Boolean) -> Unit)? = null
    private val homeRefreshInProgress: Boolean get() = homeRefreshReceipt != null
    private var swipeRefreshLayout: SwipeRefreshLayout? = null
    private var floatingActionButton: NativeComposeButton? = null
    private var composeFabRequested = true
    private var emptyView: View? = null
    private var isShowingUnsyncedFolders = false
    private var inboxSyncObservation: InboxSyncStatus.Observation? = null
    private var replayInboxSyncOnAssignment: (() -> Unit)? = null
    private var inboxSyncFrame = InboxSyncStatus.Frame()
    private var recoveredInboxSettlement = 0L
    private var committedInboxRowsRevision = 0L
    private var committedInboxRowsEmptyUnsynced = false
    private var refreshUnsyncedOnNewView = false

    // Updated with each loaded message list. A unified folder of local-only folders, like the outbox, has nothing
    // to sync.
    private var hasRemoteFolders = true

    private lateinit var adapter: MessageListAdapter

    private var searchView: NativeSearchView? = null
    private var initialSearchViewQuery: String? = null
    private var initialSearchViewIconified = true
    private var initialSearchInput = NativeSearchView.Input.NONE

    private lateinit var accountIds: Array<AccountId>
    private var accounts: List<LegacyAccount> = emptyList()

    private var account: LegacyAccount? = null

    private var currentFolder: FolderInfoHolder? = null
    private val remoteSearch = InboxRemoteSearch()
    private var remoteSearchRequest: RemoteSearchRequest? = null
    private var remoteSearchPages: RemotePageWindow? = null
    private var threadTitle: String? = null
    private var allAccounts = false
    private var sortType = SortType.SORT_DATE
    private var sortAscending = true
    private var sortDateAscending = false
    private var actionMode: ActionMode? = null
    private var hasConnectivity: Boolean? = null

    private val pendingActions = InboxPendingActions()
    private var requestedThreading = false
    private val showingThreadedList: Boolean
        get() = if (::adapter.isInitialized) adapter.committedThreading ?: requestedThreading else requestedThreading
    private var isThreadDisplay = false
    private var activeMessageRevision = 0L
    private var activeMessage: MessageReference? = null

    private fun assignActiveMessage(value: MessageReference?) {
        activeMessage = value
        activeMessageRevision++
    }

    private var rememberedSelected: MessageListSelection? = null
    private var cachedListBeforeSelectionRestore: MessageListInfo? = null
    private var lastMessageClick = 0L

    lateinit var localSearch: LocalMessageSearch
        private set
    var isSingleAccountMode = false
        private set
    private var isSingleFolderMode = false
    private val isRemoteSearch get() = remoteSearch.performed
    private var initialMessageListLoad = true

    private val isUnifiedFoldersView: Boolean
        get() = localSearch.isUnified

    private val isNewMessagesView: Boolean
        get() = localSearch.isNewMessages

    /**
     * `true` after [.onCreate] was executed. Used in [.updateTitle] to
     * make sure we don't access member variables before initialization is complete.
     */
    private var isInitialized = false

    private var error: Error? = null

    private val interactionSettings: InteractionSettings
        get() = generalSettingsManager.getConfig().interaction
    private lateinit var rowSettings: MessageListRowSettings

    /**
     * Set this to `true` when the fragment should be considered active. When active, the fragment adds its actions to
     * the toolbar. When inactive, the fragment won't add its actions to the toolbar, even it is still visible, e.g. as
     * part of an animation.
     */
    var isActive: Boolean = false
        set(value) {
            field = value
            if (!value) {
                clearPressedDocument()
                folderProjections?.ownerLost()
            } else folderProjections?.schedule()
            resetActionMode()
            invalidateMenu()
            maybeHideFloatingActionButton()
        }

    fun isSearchViewCollapsed(): Boolean {
        return searchView?.isIconified != false
    }

    fun expandSearchView() {
        searchView?.isIconified = false
    }

    val isShowAccountIndicator: Boolean
        get() = isUnifiedFoldersView || !isSingleAccountMode

    override fun onAttach(context: Context) {
        super.onAttach(context)

        fragmentListener = try {
            context as MessageListFragmentListener
        } catch (_: ClassCastException) {
            error("${context.javaClass} must implement MessageListFragmentListener")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        restoreInstanceState(savedInstanceState)
        val error = decodeArguments()
        if (error != null) {
            this.error = error
            return
        }

        rowSettings = MessageListRowSettings(LegacyMail.fontSizes, isShowAccountIndicator)
        rowSettings.update(generalSettingsManager.getConfig().display)
        adapter = createMessageListAdapter()

        generalSettingsManager.getSettingsFlow()
            .onEach {
                // A replayed aggregate can lag the synchronous snapshot, including after an import.
                val display = generalSettingsManager.getConfig().display
                if (rowSettings.update(display)) adapter.refreshRowAppearance()
                if (applyThreadingPreference(display.inboxSettings.isThreadedViewEnabled)) {
                    loadMessageList(forceUpdate = true)
                }
            }
            .launchIn(lifecycleScope)

        isInitialized = true
    }

    private fun restoreInstanceState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return

        pendingActions.restore(savedInstanceState)
        rememberedSelected = legacyViewModel.selectionState.restore(savedInstanceState)
        if (savedInstanceState.getBoolean(STATE_REMOTE_SEARCH_PERFORMED)) remoteSearch.discard()
        initialSearchViewQuery = savedInstanceState.getString(STATE_SEARCH_VIEW_QUERY)
        initialSearchViewIconified = savedInstanceState.getBoolean(STATE_SEARCH_VIEW_ICONIFIED, true)
        initialSearchInput = NativeSearchView.Input.entries.getOrNull(savedInstanceState.getInt(STATE_SEARCH_INPUT))
            ?: NativeSearchView.Input.NONE
        val messageReferenceString = savedInstanceState.getString(STATE_ACTIVE_MESSAGE)
        assignActiveMessage(MessageReference.parse(messageReferenceString))
    }

    internal fun applyThreadingPreference(enabled: Boolean): Boolean {
        val arguments = requireArguments()
        // Older saved flat routes did not record whether they allowed grouping.
        val allowThreading = arguments.getBoolean(
            ARG_ALLOW_THREADING,
            arguments.getBoolean(ARG_THREADED_LIST, false),
        )
        val threaded = enabled && allowThreading && !arguments.getBoolean(ARG_IS_THREAD_DISPLAY, false)
        if (requestedThreading == threaded) return false
        requestedThreading = threaded
        return true
    }

    internal fun applyCurrentThreadingPreference() {
        val inboxSettings = generalSettingsManager.getConfig().display.inboxSettings
        applyThreadingPreference(inboxSettings.isThreadedViewEnabled)
    }

    private fun decodeArguments(): Error? {
        val arguments = requireArguments()
        isThreadDisplay = arguments.getBoolean(ARG_IS_THREAD_DISPLAY, false)
        applyCurrentThreadingPreference()

        localSearch = arguments.getByteArray(ARG_SEARCH)?.let {
            LocalMessageSearchSerializer.deserialize(it)
        }!!

        allAccounts = localSearch.searchAllAccounts()
        val searchAccounts = localSearch.getLegacyAccounts(accountManager).also {
            accounts = it
        }
        if (searchAccounts.size == 1) {
            isSingleAccountMode = true
            val singleAccount = searchAccounts[0]
            account = singleAccount
            accountIds = arrayOf(singleAccount.id)
        } else {
            isSingleAccountMode = false
            account = null
            accountIds = searchAccounts.map { it.id }.toTypedArray()
        }

        isSingleFolderMode = false
        if (isSingleAccountMode && localSearch.folderIds.size == 1) {
            try {
                val account = checkNotNull(account)
                val folderId = localSearch.folderIds[0]
                currentFolder = getFolderInfoHolder(account, folderId)
                isSingleFolderMode = true
            } catch (e: MessagingException) {
                return Error.FolderNotFound
            }
        }

        return null
    }

    private fun createMessageListAdapter(): MessageListAdapter {
        @OptIn(ExperimentalTime::class)
        return MessageListAdapter(
            layoutInflater = layoutInflater,
            contactsPictureLoader = DI.get<ContactPictureLoader>(),
            listItemListener = this,
            appearance = { rowSettings.forGrouping(showingThreadedList) },
            formatDate = { timestamp ->
                relativeDateTimeFormatter.formatDate(timestamp, rowSettings.dateTimeFormat)
            },
        ).apply {
            activeMessage = this@LegacyMessageListFragment.activeMessage
        }
    }

    private var nativeHomeBackdrop: MessageListBackdrop? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return if (error == null) {
            inflater.inflate(R.layout.message_list_fragment, container, false).also { view ->
                setFragmentResultListener(
                    SetupArchiveFolderDialogFragmentFactory.RESULT_CODE_DISMISS_REQUEST_KEY,
                ) { key, bundle ->
                    logger.debug(logTag) {
                        "SetupArchiveFolderDialogFragment fragment listener triggered with " +
                            "key: $key and bundle: $bundle"
                    }
                    loadMessageList(forceUpdate = true)
                }
            }
        } else {
            inflater.inflate(R.layout.message_list_error, container, false)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindNativeHomePalette(view)
        val menuHost: MenuHost = requireActivity()

        menuHost.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    if (!isActive) return
                    menuInflater.inflate(R.menu.message_list_option_menu, menu)
                    if (BuildConfig.FEATURE_DEBUG) menuInflater.inflate(R.menu.message_list_debug_actions, menu)
                }

                override fun onPrepareMenu(menu: Menu) {
                    if (!isActive) return
                    prepareSearchMenu(menu)
                    prepareMenu(menu)
                    if (BuildConfig.FEATURE_DEBUG) prepareDebugMenu(menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (!isActive) return false
                    return selectMenuItem(menuItem)
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )

        if (error == null) {
            val messageList = legacyViewModel.getMessageListLiveData()
            cachedListBeforeSelectionRestore = if (rememberedSelected == null) null else messageList.value
            messageList.observe(viewLifecycleOwner, ::setMessageList)
            legacyViewModel.loadFailed.observe(viewLifecycleOwner, ::showLoadFailure)
            initializeMessageListLayout(view)
        } else {
            initializeErrorLayout(view)
        }
    }

    private fun bindNativeHomePalette(view: View) {
        val dark = view.context.nativeThemeIsDark()
        val colors = view.context.nativeSemanticPalette(dark)
        if (::adapter.isInitialized) adapter.bindWindowPalette(view.context, colors, dark)
        val backdrop = nativeHomeBackdrop ?: MessageListBackdrop(view, colors.background, dark).also { nativeHomeBackdrop = it }
        backdrop.bind(colors.background, dark)
        view.findViewById<NativeXmlTextView>(R.id.message_list_empty_message)
            ?.bindNativeTextRole(NativeTextInk.CONTENT)
        view.findViewById<NativeXmlTextView>(R.id.message_list_empty_hint)
            ?.bindNativeTextRole(NativeTextInk.MUTED)
        view.findViewById<NativeXmlTextView>(R.id.message_list_load_error)
            ?.bindNativeTextRole(NativeTextInk.CONTENT)
        view.findViewById<MaterialActionButton>(R.id.message_list_retry)?.let { retry ->
            retry.bind(getString(R.string.message_list_retry), retry.isEnabled, dark)
        }
        view.findViewById<NativeXmlTextView>(R.id.message_list_error_message)
            ?.bindNativeTextRole(NativeTextInk.CONTENT)
        view.findViewById<ImageView>(R.id.message_list_error_icon)
            ?.imageTintList = ColorStateList.valueOf(colors.error)
        view.findViewById<SwipeRefreshLayout>(R.id.swiperefresh)?.let { refresh ->
            refresh.bindMessageListIndicator(colors)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.let(::bindNativeHomePalette)
    }

    private fun initializeErrorLayout(view: View) {
        val errorMessageView = view.findViewById<TextView>(R.id.message_list_error_message)
        errorMessageView.text = getString(error!!.errorText)
    }

    private fun initializeMessageListLayout(view: View) {
        initializeSwipeRefreshLayout(view)
        initializeFloatingActionButton(view)
        initializeRecyclerView(view)
        emptyView = view.findViewById(R.id.message_list_empty)
        val panel = view.findViewById<LinearLayout>(R.id.message_list_load_error_panel)
        val retry = MaterialActionButton(panel.context, MaterialActionButton.Role.TONAL) {}.apply {
            id = R.id.message_list_retry
            bind(getString(R.string.message_list_retry), true, context.nativeThemeIsDark()) {
                val fragment = this@LegacyMessageListFragment
                if (fragment.view === view && fragmentListener.ownsMessageList(fragment)) {
                    isEnabled = false
                    if (!legacyViewModel.retryMessageList()) isEnabled = true
                }
            }
        }
        panel.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = panel.context.listDp(8)
        })

        // This needs to be done before loading the message list below
        initializeSortSettings()
        observeInboxSync()

        val refresh = refreshUnsyncedOnNewView || cachedListBeforeSelectionRestore != null
        refreshUnsyncedOnNewView = false
        loadMessageList(forceUpdate = refresh)
    }

    private fun initializeSwipeRefreshLayout(view: View) {
        val swipeRefreshLayout = view.findViewById<SwipeRefreshLayout>(R.id.swiperefresh)

        val actionLabel = if (isManualSearch) {
            R.string.action_remote_search
        } else {
            R.string.navigation_drawer_dropdown_action_sync_account
        }
        swipeRefreshLayout.bindMessageListRefresh(
            list = view.findViewById(R.id.message_list),
            actionLabel = getString(actionLabel),
        ) {
            when (refreshAction()) {
                InboxLoading.SEARCH -> onRemoteSearchRequested()
                InboxLoading.SYNC -> checkMail()
                else -> swipeRefreshLayout.isRefreshing = false
            }
        }

        // Disable pull-to-refresh until the message list has been loaded
        swipeRefreshLayout.isEnabled = false

        this.swipeRefreshLayout = swipeRefreshLayout
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // SwipeRefreshLayout restores the spinner flag, but its callback belongs to the old view.
        swipeRefreshLayout?.isRefreshing = false
    }

    private fun initializeFloatingActionButton(view: View) {
        val floatingActionButton = view.findViewById<NativeComposeButton>(R.id.floating_action_button)
        floatingActionButton.setOnClickListener { onCompose() }
        this.floatingActionButton = floatingActionButton
        updateComposeFabVisibility()

        ViewCompat.setOnApplyWindowInsetsListener(floatingActionButton) { v, windowInsets ->
            val insets = windowInsets.getInsets(systemBars())

            v.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                val fabMargin = view.resources.getDimensionPixelSize(R.dimen.floatingActionButtonMargin)

                bottomMargin = fabMargin
                rightMargin = fabMargin + insets.right
                leftMargin = fabMargin + insets.left
            }

            windowInsets
        }
    }

    private fun initializeRecyclerView(view: View) {
        val recyclerView = view.findViewById<RecyclerView>(R.id.message_list)

        recyclerView.layoutManager = MessageListLayoutManager(recyclerView.context)
        recyclerView.itemAnimator = MessageListItemAnimator()

        val itemTouchHelper = InboxSwipeHost(
            recyclerView,
            MessageListSwipeCallback(
                context = requireContext(),
                scope = viewLifecycleOwner.lifecycleScope,
                resourceProvider = SwipeResourceProvider(requireContext()),
                swipeActionSupportProvider = swipeActionSupportProvider,
                swipeActions = buildSwipeActions(viewLifecycleOwner.lifecycleScope),
                adapter = adapter,
                listener = swipeListener,
                accounts = accounts,
            ),
        )

        recyclerView.adapter = adapter

        val isDisplayInAppNotificationEnabled = featureFlagProvider
            .provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS) == FeatureFlagResult.Enabled
        if (isDisplayInAppNotificationEnabled) {
            view.findViewById<FrameLayout>(R.id.banner_global_compose_view).apply {
                val host = NativeInAppNotificationHost(
                    context = requireContext(),
                    lifecycleOwner = viewLifecycleOwner,
                    onActionClick = ::onNotificationActionClick,
                    enabled = persistentSetOf(
                        DisplayInAppNotificationFlag.BannerGlobalNotifications,
                        DisplayInAppNotificationFlag.SnackbarNotifications,
                    ),
                    onSnackbarNotificationEvent = ::onSnackbarInAppNotificationEvent,
                    eventFilter = ::filterInAppNotificationEvents,
                )
                host.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                    recyclerView.updatePadding(top = bottom - top)
                }
                addView(host, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

        this.recyclerView = recyclerView
        this.itemTouchHelper = itemTouchHelper
    }

    private fun requireCoordinatorLayout(): CoordinatorLayout {
        val coordinatorLayout = coordinatorLayout
            ?: requireView().findViewById<CoordinatorLayout>(R.id.message_list_coordinator)
                .also { coordinatorLayout = it }

        return coordinatorLayout ?: error("Coordinator layout not initialized")
    }

    private suspend fun onSnackbarInAppNotificationEvent(visual: SnackbarVisual) {
        val (message, action, duration) = visual
        NativeNotice.make(
            requireCoordinatorLayout(),
            message,
            when (duration) {
                SnackbarDuration.Short -> NativeNotice.LENGTH_SHORT
                SnackbarDuration.Long -> NativeNotice.LENGTH_LONG
                SnackbarDuration.Indefinite -> NativeNotice.LENGTH_INDEFINITE
            },
        ).apply {
            if (action != null) {
                setAction(
                    action.resolveTitle(),
                ) {
                    onNotificationActionClick(action)
                }
            }
        }.show()
    }







    private fun initializeSortSettings() {
        if (isSingleAccountMode) {
            val account = checkNotNull(this.account)
            sortType = account.sortType
            sortAscending = account.sortAscending[sortType] ?: sortType.isDefaultAscending
            sortDateAscending = account.sortAscending[SortType.SORT_DATE] ?: SortType.SORT_DATE.isDefaultAscending
        } else {
            sortType = LegacyMail.sortType
            sortAscending = LegacyMail.isSortAscending(sortType)
            sortDateAscending = LegacyMail.isSortAscending(SortType.SORT_DATE)
        }
    }

    private fun loadMessageList(forceUpdate: Boolean = false) {
        val config = MessageListConfig(
            localSearch,
            requestedThreading,
            sortType,
            sortAscending,
            sortDateAscending,
            activeMessage,
            legacyViewModel.messageSortOverrides,
        )

        if (forceUpdate) {
            accounts = config.search.getLegacyAccounts(accountManager)
        }

        legacyViewModel.loadMessageList(config, forceUpdate)
    }

    private fun observeInboxSync() {
        val list = recyclerView ?: return
        val displayed = account?.id?.let { id ->
            currentFolder?.databaseId?.let { InboxSyncStatus.Mailbox(id, it) }
        }
        val observation = messagingController.observeInboxSync(accountIds.toSet(), localSearch.folderIds.toSet(), displayed)
        inboxSyncObservation = observation
        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val paint = InboxSyncPaint()
                fun applyFrame(next: InboxSyncStatus.Frame) {
                    val revision = paint.ownerRevision
                    fun owns() = paint.ownerRevision == revision &&
                        owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && ownsInboxSyncView(observation, list)
                    if (!owns() || observation.frames.value.sequence != next.sequence) return
                    val previous = paint.begin()
                    inboxSyncFrame = next
                    if (previous?.folderBusy != next.folderBusy) updateFooterText(next)
                    if (!owns()) return
                    if (previous?.busy != next.busy) setInboxAmbientProgress(next.busy)
                    if (!owns()) return
                    if (!isManualSearch && (previous == null || previous.folderBusy != next.folderBusy ||
                            previous.completed != next.completed || previous.total != next.total)
                    ) {
                        setWindowProgress(next)
                    }
                    if (!owns()) return
                    paint.complete(next)
                    reloadUnsyncedAfterSync()
                }

                val replay: () -> Unit = {
                    val revision = paint.resetOwner()
                    // Back-stack callbacks may assign a list after its first RESUMED emission.
                    // Reuse its paint baseline, but defer effects until the assignment has returned.
                    list.post {
                        if (paint.ownerRevision == revision) applyFrame(observation.frames.value)
                    }
                }
                replayInboxSyncOnAssignment = replay
                try {
                    observation.frames.collect { applyFrame(it) }
                } finally {
                    paint.resetOwner()
                    if (replayInboxSyncOnAssignment === replay) replayInboxSyncOnAssignment = null
                }
            }
        }
    }

    internal fun onInboxSyncOwnerAssigned() {
        replayInboxSyncOnAssignment?.invoke()
    }

    private fun ownsInboxSyncView(observation: InboxSyncStatus.Observation, list: RecyclerView) =
        inboxSyncObservation === observation && recyclerView === list && isResumed && fragmentListener.ownsMessageList(this)

    private fun setInboxAmbientProgress(busy: Boolean) {
        if (fragmentListener.ownsMessageList(this)) fragmentListener.setMessageListProgressEnabled(this, busy)
    }

    private fun hasCurrentInboxRows() = legacyViewModel.ownsRowsRevision(committedInboxRowsRevision)

    private fun reloadUnsyncedAfterSync() {
        val observation = inboxSyncObservation ?: return
        val list = recyclerView ?: return
        val frame = inboxSyncFrame
        // Numeric progress and already-acknowledged completions never cross JNI.
        if (frame.busy || frame.settled <= recoveredInboxSettlement) return
        fun owns() = ownsInboxSyncView(observation, list) && observation.frames.value.sequence == frame.sequence
        if (!owns()) return
        val rows = when {
            !hasCurrentInboxRows() -> InboxLoading.LOCAL_ROWS_PENDING
            committedInboxRowsEmptyUnsynced -> InboxLoading.LOCAL_ROWS_EMPTY_UNSYNCED
            else -> InboxLoading.LOCAL_ROWS_OTHER
        }
        val receipt = InboxLoading.recoverLocalV1(recoveredInboxSettlement, frame.settled, rows)
        if (receipt == 0L || !owns() || !hasCurrentInboxRows()) return
        recoveredInboxSettlement = if (receipt < 0L) -receipt else receipt
        if (receipt < 0L) loadMessageList(forceUpdate = true)
    }

    fun updateTitle() {
        if (!fragmentListener.ownsMessageList(this)) return
        if (error != null) {
            fragmentListener.setMessageListTitle(getString(R.string.message_list_error_title))
            return
        } else if (!isInitialized) {
            return
        }

        setWindowTitle()

        if (!localSearch.isManualSearch) {
            setWindowProgress()
        }
    }

    private fun setWindowProgress(
        frame: InboxSyncStatus.Frame = inboxSyncObservation?.frames?.value ?: inboxSyncFrame,
    ) {
        if (!fragmentListener.ownsMessageList(this)) return
        fragmentListener.setMessageListProgress(
            this,
            if (frame.folderBusy) InboxLoading.progress(frame.completed, frame.total, MAX_PROGRESS) else 0,
        )
    }

    private fun setWindowTitle() {
        val title = when {
            isUnifiedFoldersView -> getString(localSearch.unifiedFolderTitleResId)
            isNewMessagesView -> getString(R.string.new_messages_title)
            isManualSearch -> getString(R.string.search_results)
            isThreadDisplay -> threadTitle ?: ""
            isSingleFolderMode -> currentFolder!!.displayName
            else -> ""
        }

        val subtitle = account.let { account ->
            if (account == null || isUnifiedFoldersView || accountManager.findAll().size == 1) {
                null
            } else {
                account.profile.name
            }
        }

        fragmentListener.setMessageListTitle(title, subtitle)
    }

    override fun onFooterClicked() {
        val account = this.account ?: return
        val currentFolder = this.currentFolder ?: return
        if (folderFooter() == InboxLoading.NEXT) {
            messagingController.loadMoreMessages(account.id, currentFolder.databaseId)
        } else {
            val window = remoteSearchPages ?: return
            val surface = swipeRefreshLayout ?: return
            if (!fragmentListener.ownsMessageList(this)) return
            if (window.page.account != account.id.toString() || window.page.folderId != currentFolder.databaseId) return
            val request = remoteSearchRequest ?: RemoteSearchRequest(surface, account.id, currentFolder.databaseId)
                .also { remoteSearchRequest = it }
            request.loadNext(window, account.remoteSearchNumResults)
        }
    }

    private var heldPressCancellation: (() -> Unit)? = null

    private fun clearPressedDocument() {
        retirePressedRenderer()
        pressedDocument?.second?.cancel()
        pressedDocument = null
    }

    override fun onMessageRowDown(item: MessageListItem): (() -> Unit)? {
        folderProjections?.interrupt()
        clearPressedDocument()
        if (!isActive || adapter.selectedCount != 0 || showingThreadedList && item.threadCount > 1 ||
            item.folderId == item.account.draftsFolderId || item.isMessageEncrypted || item.hasAttachments ||
            recyclerView?.scrollState != RecyclerView.SCROLL_STATE_IDLE ||
            SystemClock.elapsedRealtime() - lastMessageClick < MINIMUM_CLICK_INTERVAL
        ) return null
        val reference = item.messageReference
        val list = recyclerView
        if (fragmentListener.readerOwnsDocument(reference, item, list)) return null
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val pool = if (list != null && list.isShown && list.hasWindowFocus() && !item.isInOutbox &&
            list.width > 0 && list.height > 0 && fragmentListener.canStageRowDocument()
        ) ReaderBodyPool.from(list.context)?.takeIf { it.hasReady } else null
        val press = pool?.let { PressedReaderDocument(it, item, generation) }
        pressedRenderer = press
        lateinit var pending: Deferred<Long?>
        val cancel: () -> Unit = { if (pressedDocument?.second === pending) clearPressedDocument() }
        heldPressCancellation = cancel
        pending = if (press == null || pool == null || list == null) {
            viewLifecycleOwner.lifecycleScope.async(Dispatchers.IO) {
                readerLoaderFactory.prepareLocalReaderDocument(reference, generation)
            }
        } else viewLifecycleOwner.lifecycleScope.async {
            var prepared: String? = null
            var authored = false
            var authoredBody: PressedReaderDocument.AuthoredBody = PressedReaderDocument.AuthoredBody.Html
            var policy: MessageLoaderHelperFactory.PreparedReaderImagePolicy? = null
            val result = readerLoaderFactory.prepareLocalReaderDocument(
                reference, generation, item.databaseId, includePlainText = true,
                onPressedPlain = { html, imagePolicy -> prepared = html; policy = imagePolicy },
                onPressedHtml = { html, imagePolicy -> prepared = html; policy = imagePolicy; authored = true },
                onPressedAlternativeHtml = { html, imagePolicy, stamp ->
                    prepared = html; policy = imagePolicy; authored = true
                    authoredBody = PressedReaderDocument.AuthoredBody.AlternativeHtml(stamp)
                },
                onImagePolicy = null,
            )
            val html = prepared
            val imagePolicy = policy
            if (html != null && imagePolicy != null && pressedRenderer === press) {
                val stage = activity?.findViewById<FrameLayout>(R.id.reader_pressed_document_stage)
                fun eligible() = pressedRenderer === press && isActive && recyclerView === list &&
                    list.isShown && list.hasWindowFocus() && list.width > 0 && list.height > 0 &&
                    list.scrollState == RecyclerView.SCROLL_STATE_IDLE && fragmentListener.canStageRowDocument() &&
                    readerLoaderFactory.currentPressedAccount(imagePolicy) === item.account
                if (stage != null && pool.hasReady && eligible()) {
                    val original = activity?.let {
                        androidx.lifecycle.ViewModelProvider(it)[ReaderColorChoices::class.java].usesOriginal(item.messageReference)
                    } == true
                    if (authored) {
                        press.stageAuthored(stage, html, imagePolicy, pressedConfig, original,
                            readerLoaderFactory::resolvePressedProjection, ::eligible, authoredBody)
                    } else {
                        press.stage(stage, list.width, list.height, html, imagePolicy, pressedConfig, original)
                    }
                }
            }
            result
        }
        pressedDocument = reference to pending
        return cancel
    }

    override fun onMessageRowUp(cancelPress: () -> Unit) {
        if (heldPressCancellation !== cancelPress) return
        heldPressCancellation = null
    }

    fun ownsPressedDocument(reference: MessageReference): Boolean = pressedDocument?.first == reference

    fun takePressedDocument(reference: MessageReference): Deferred<Long?>? {
        val pending = pressedDocument ?: return null
        if (pending.first != reference) {
            clearPressedDocument()
            return null
        }
        pressedDocument = null
        return pending.second
    }

    fun retirePressedRenderer() {
        heldPressCancellation = null
        pressedRenderer?.close()
        pressedRenderer = null
    }



    fun transferPressedRenderer(reference: MessageReference, target: MessageViewContainerFragment) {
        heldPressCancellation = null
        val press = pressedRenderer ?: return
        pressedRenderer = null
        if (press.hasLease && press.reference == reference) target.holdPressedRenderer(press) else press.close()
    }

    override fun onMessageClicked(messageListItem: MessageListItem) {
        if (!isActive) {
            // Ignore click events that are delivered after the Fragment is no longer active. This could happen when
            // the user taps two messages at almost the same time and the first tap opens a new MessageListFragment.
            return
        }

        val clickTime = SystemClock.elapsedRealtime()
        if (clickTime - lastMessageClick < MINIMUM_CLICK_INTERVAL) return

        if (adapter.selectedCount > 0) {
            toggleMessageSelect(messageListItem)
        } else {
            lastMessageClick = clickTime
            if (showingThreadedList && messageListItem.threadCount > 1) {
                fragmentListener.showThread(messageListItem.account.id, messageListItem.threadRoot)
            } else {
                val list = recyclerView
                val fromKeyboard = list != null && !list.isInTouchMode &&
                    list.findFocus() is NativeMessageItemView && selectedMessage == messageListItem.messageReference
                openMessage(messageListItem.messageReference)
                // The fullscreen reader deactivates this fragment. Split view keeps the list visible.
                keyboardReaderOrigin = messageListItem.messageReference.takeIf { fromKeyboard && !isActive }
            }
        }
    }

    override fun onDestroyView() {
        homeRefreshReceipt = null
        retireInboxSync()
        retireRemoteSearch(destroyingView = true)
        keyboardReaderOrigin = null
        folderProjections?.close()
        folderProjections = null
        clearPressedDocument()
        listUpdate?.cancel()
        listUpdate = null
        if (::adapter.isInitialized) adapter.clearWindowPalette()
        nativeHomeBackdrop?.retire()
        nativeHomeBackdrop = null
        coordinatorLayout = null
        itemTouchHelper?.close()
        recyclerView = null
        itemTouchHelper = null
        swipeRefreshLayout = null
        floatingActionButton = null
        emptyView = null

        if (isNewMessagesView && !requireActivity().isChangingConfigurations) {
            account?.id?.let { messagingController.clearNewMessages(it) }
        }

        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (error != null) return

        legacyViewModel.selectionState.save(outState, rememberedSelected ?: adapter.captureSelection())
        outState.putBoolean(STATE_REMOTE_SEARCH_PERFORMED, isRemoteSearch)
        // A second configuration change may arrive before the restored toolbar is attached.
        outState.putString(STATE_SEARCH_VIEW_QUERY, searchView?.query?.toString() ?: initialSearchViewQuery)
        outState.putBoolean(STATE_SEARCH_VIEW_ICONIFIED, searchView?.isIconified ?: initialSearchViewIconified)
        outState.putInt(STATE_SEARCH_INPUT, (searchView?.draftInput ?: initialSearchInput).ordinal)
        pendingActions.save(outState)
        if (activeMessage != null) {
            outState.putString(STATE_ACTIVE_MESSAGE, activeMessage!!.toIdentityString())
        }
    }

    private fun getFolderInfoHolder(account: LegacyAccount, folderId: Long): FolderInfoHolder {
        val localStore = localStoreProvider.getInstance(account.id)
        val localFolder = localStore.getFolder(folderId)
        localFolder.open()
        return FolderInfoHolder(folderNameFormatter, localFolder, account)
    }

    override fun onResume() {
        super.onResume()
        folderProjections?.resume()
        // Legacy font settings can change independently of the general settings flow.
        if (::rowSettings.isInitialized && rowSettings.update(generalSettingsManager.getConfig().display)) {
            adapter.refreshRowAppearance()
        }
        view?.let(::bindNativeHomePalette)

        if (hasConnectivity == null) {
            hasConnectivity = connectivityManager.isNetworkAvailable()
        }

        updateTitle()
    }

    override fun onPause() {
        folderProjections?.ownerLost()
        super.onPause()
    }

    private fun retireInboxSync() {
        val observation = inboxSyncObservation ?: return
        inboxSyncObservation = null
        observation.close()
        // A retained ViewModel can replay the old empty window after view recreation.
        refreshUnsyncedOnNewView = committedInboxRowsEmptyUnsynced && hasCurrentInboxRows()
        recoveredInboxSettlement = 0L
        committedInboxRowsRevision = 0L
        committedInboxRowsEmptyUnsynced = false
        inboxSyncFrame = InboxSyncStatus.Frame()
        fragmentListener.setMessageListProgressEnabled(this, false)
        fragmentListener.setMessageListProgress(this, 0)
    }

    private fun goBack() {
        fragmentListener.goBack()
    }

    private val composeAccountId: AccountId?
        get() = if (isSingleAccountMode) account?.id else null

    fun onCompose() {
        fragmentListener.onCompose(composeAccountId)
    }

    private fun onRemoteSearchRequested() {
        val account = this.account ?: return
        val folderId = currentFolder?.databaseId ?: return
        val surface = swipeRefreshLayout ?: return
        if (!fragmentListener.ownsMessageList(this) || !remoteSearch.begin()) return
        val request = RemoteSearchRequest(surface, account.id, folderId)
        remoteSearchRequest = request
        surface.isEnabled = false
        if (!request.isCurrent()) return
        val future = try {
            messagingController.searchRemoteMessages(
                account.id, folderId, localSearch.remoteSearchArguments, null, null, request,
            )
        } catch (_: RejectedExecutionException) {
            null
        }
        if (!request.isCurrent() || !remoteSearch.pending) {
            cancelRemoteSearchFuture(future)
            return
        }
        request.future = future
        if (future == null) {
            request.finish(null, account.remoteSearchNumResults, success = false)
        } else {
            legacyViewModel.getMessageListLiveData().value?.let(::updateEmptyState)
        }
        if (request.isCurrent()) invalidateMenu()
    }

    private fun changeSort(requested: SortType?) {
        val account = this.account
        val decision = InboxSort.choose(this.sortType, sortAscending, requested, account)
        val sortType = decision.field
        val resolvedAscending = decision.ascending
        this.sortType = sortType
        sortAscending = resolvedAscending
        sortDateAscending = decision.dateAscending
        if (account != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val updatedAccount = accountManager.updateSync(account.id) { latestAccount ->
                    latestAccount.copy(
                        sortType = sortType,
                        sortAscending = latestAccount.sortAscending + (sortType to resolvedAscending),
                    )
                }
                if (updatedAccount != null) {
                    this@LegacyMessageListFragment.account = updatedAccount
                }
            }
        } else {
            LegacyMail.sortType = sortType
            LegacyMail.setSortAscending(sortType, resolvedAscending)
            LegacyMail.saveSettingsAsync()
        }

        reSort()
    }

    private fun reSort() {
        val directions = when (sortType) {
            SortType.SORT_DATE, SortType.SORT_ARRIVAL -> R.array.inbox_sort_time
            SortType.SORT_SUBJECT -> R.array.inbox_sort_subject
            SortType.SORT_SENDER -> R.array.inbox_sort_sender
            SortType.SORT_UNREAD -> R.array.inbox_sort_unread
            SortType.SORT_FLAGGED -> R.array.inbox_sort_starred
            SortType.SORT_ATTACHMENT -> R.array.inbox_sort_attachment
        }
        val caption = resources.getTextArray(directions)[if (sortAscending) 0 else 1]
        Toast.makeText(activity, caption, Toast.LENGTH_SHORT).show()
        loadMessageList()
    }

    fun onCycleSort() {
        changeSort(null)
    }

    private fun onDelete(items: List<MessageListItem>) {
        val targets = InboxPendingActions.Targets(
            items.map { it.messageReference }, showingThreadedList, InboxPendingActions.DeleteRows(
                LongArray(items.size) { items[it].databaseId }, LongArray(items.size) { items[it].uidValidity },
            ),
        )
        if (interactionSettings.isConfirmDelete) {
            confirmMessageAction(Confirmation.Delete, items, targets)
        } else {
            stagePendingDelete(targets)
        }
    }

    private fun stagePendingDelete(targets: InboxPendingActions.Targets) {
        val proof = targets.deleteRows?.takeIf { it.matches(targets.messages.size) } ?: return
        val rows = targets.messages.mapIndexed { index, reference -> UiDeleteRow(reference, proof.ids[index], proof.epochs[index]) }
        onDeleteConfirmed(targets.messages, targets.threaded) { _, threaded ->
            (activity as? MessageHomeActivity)?.stageUiDeletion(rows, threaded)
        }
    }

    internal fun onDeleteConfirmed(
        messages: List<MessageReference>, threaded: Boolean = showingThreadedList,
        stage: (List<MessageReference>, Boolean) -> Unit,
    ) {
        if (isOutbox) {
            performOutboxDeleteIfAvailable(messagingController, messages) { stage(messages, threaded) }
        } else {
            stage(messages, threaded)
        }
    }

    private fun onExpunge() {
        currentFolder?.let { folderInfoHolder ->
            account?.id?.let { messagingController.expunge(it, folderInfoHolder.databaseId) }
        }
    }

    private fun onEmptyFolder(prompt: Confirmation) {
        if (isShowingEmptyTarget(prompt)) showDialog(prompt)
    }

    private fun isShowingEmptyTarget(prompt: Confirmation): Boolean {
        if (!isSingleFolderMode) return false
        val current = currentFolder!!.databaseId
        val owner = account!!
        return current == if (prompt == Confirmation.EmptySpam) owner.spamFolderId else owner.trashFolderId
    }

    private fun confirmMessageAction(
        prompt: Confirmation, items: List<MessageListItem>, targets: InboxPendingActions.Targets,
    ) {
        val ids = items.mapTo(mutableSetOf()) {
            if (adapter.getPosition(it) == null) return
            it.uniqueId
        }
        val count = if (ids == adapter.selected) adapter.selectedCount else adapter.selectionOf(ids).messageCount
        if (count == 0) return
        showDialog(prompt, count, pendingActions.issue(checkNotNull(prompt.kind), targets))
    }

    private enum class Confirmation(val id: Int, val title: Int, val body: Int, val confirm: Int, val cancel: Int) {
        Spam(R.id.dialog_confirm_spam, R.string.dialog_confirm_spam_title, R.plurals.dialog_confirm_spam_message,
            R.string.dialog_confirm_spam_confirm_button, R.string.dialog_confirm_spam_cancel_button),
        Delete(R.id.dialog_confirm_delete, R.string.dialog_confirm_delete_title, R.plurals.dialog_confirm_delete_messages,
            R.string.dialog_confirm_delete_confirm_button, R.string.dialog_confirm_delete_cancel_button),
        ReadAll(R.id.dialog_confirm_mark_all_as_read, R.string.dialog_confirm_mark_all_as_read_title,
            R.string.dialog_confirm_mark_all_as_read_message, R.string.dialog_confirm_mark_all_as_read_confirm_button,
            R.string.dialog_confirm_mark_all_as_read_cancel_button),
        EmptySpam(R.id.dialog_confirm_empty_spam, R.string.dialog_confirm_empty_spam_title,
            R.string.dialog_confirm_empty_spam_message, R.string.dialog_confirm_delete_confirm_button,
            R.string.dialog_confirm_delete_cancel_button),
        EmptyTrash(R.id.dialog_confirm_empty_trash, R.string.dialog_confirm_empty_trash_title,
            R.string.dialog_confirm_empty_trash_message, R.string.dialog_confirm_delete_confirm_button,
            R.string.dialog_confirm_delete_cancel_button);

        val plan get() = InboxRefiling.confirmation(ordinal)
        val snapshotFolder get() = plan and 4 != 0
        val kind get() = PendingActionKind.entries.getOrNull(((plan ushr 4) and 3) - 1)

        companion object { fun fromId(id: Int) = entries.firstOrNull { it.id == id } }
    }

    private fun showDialog(prompt: Confirmation, selectionCount: Int = 1, requestId: String? = null) {
        val plan = prompt.plan
        val title = getString(prompt.title)
        val message = if (plan and 8 != 0) resources.getQuantityString(prompt.body, selectionCount, selectionCount)
            else getString(prompt.body)
        val confirm = getString(prompt.confirm)
        val cancel = getString(prompt.cancel)
        val dialog = if (plan and 1 != 0) ConfirmationDialogFragment.newDestructiveInstance(prompt.id, title, message, confirm, cancel)
            else ConfirmationDialogFragment.newInstance(prompt.id, title, message, confirm, cancel)
        if (plan and 2 != 0) dialog.setEntryEdge(app.smallthings.email.core.ui.dialog.NativeSheetEdge.TOP)
        if (prompt.snapshotFolder) {
            val folder = currentFolder ?: return
            val confirmedAccount = account ?: return
            val accountId = confirmedAccount.id
            dialog.requireArguments().apply {
                putSerializable(ARG_EMPTY_SCOPE, IncomingMailboxScope(confirmedAccount))
                putString(ARG_EMPTY_ACCOUNT, accountId.toString())
                putLong(ARG_EMPTY_FOLDER, folder.databaseId)
                putString(ARG_EMPTY_SERVER_ID, folder.serverId)
            }
        }
        if (requestId != null) dialog.requireArguments().putString(ARG_ACTION_REQUEST_ID, requestId)
        dialog.setTargetFragment(this, prompt.id)
        dialog.show(parentFragmentManager, "dialog-${prompt.id}")
    }

    private fun prepareSearchMenu(menu: Menu) {
        val searchItem = menu.findItem(R.id.search)
        searchItem.isVisible = !isManualSearch

        if (!searchItem.isVisible) return

        searchView?.let { searchView ->
            searchItem.actionView = searchView
            return
        }

        val searchView = searchItem.actionView as NativeSearchView
        searchView.maxWidth = Int.MAX_VALUE
        searchView.queryHint = resources.getString(R.string.search_action)
        searchView.setOnQueryTextListener(
            object : NativeSearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String): Boolean {
                    onSearchRequested(query)
                    collapseSearchView()
                    return true
                }

                override fun onQueryTextChange(s: String): Boolean {
                    return false
                }
            },
        )

        searchView.restoreDraft(initialSearchViewQuery, initialSearchViewIconified, initialSearchInput)

        this.searchView = searchView
    }

    private fun prepareMenu(menu: Menu) {
        prepareSortMenu(menu)
        menu.findItem(R.id.select_all).isVisible = true
        menu.findItem(R.id.mark_all_as_read).isVisible = isMarkAllAsReadSupported
        menu.findItem(R.id.empty_spam).isVisible = isShowingEmptyTarget(Confirmation.EmptySpam)
        menu.findItem(R.id.empty_trash).isVisible = isShowingEmptyTarget(Confirmation.EmptyTrash)

        if (isSingleAccountMode) {
            menu.findItem(R.id.send_messages).isVisible = isOutbox
            menu.findItem(R.id.expunge).isVisible = isRemoteFolder && shouldShowExpungeAction()
        } else {
            menu.findItem(R.id.send_messages).isVisible = false
            menu.findItem(R.id.expunge).isVisible = false
        }

        menu.findItem(R.id.search_remote).isVisible = isManualSearch && refreshAction() == InboxLoading.SEARCH
        menu.findItem(R.id.search_everywhere).isVisible = isManualSearch && !localSearch.searchAllAccounts()
    }

    private fun prepareSortMenu(menu: Menu) {
        menu.findItem(R.id.set_sort).isVisible = true
        menu.findItem(getSelectedSortId()).isChecked = true
    }

    private fun getSelectedSortId(): Int {
        return when (this.sortType) {
            SortType.SORT_DATE -> R.id.set_sort_date
            SortType.SORT_ARRIVAL -> R.id.set_sort_arrival
            SortType.SORT_SUBJECT -> R.id.set_sort_subject
            SortType.SORT_SENDER -> R.id.set_sort_sender
            SortType.SORT_UNREAD -> R.id.set_sort_unread
            SortType.SORT_FLAGGED -> R.id.set_sort_flag
            SortType.SORT_ATTACHMENT -> R.id.set_sort_attach
        }
    }

    private fun prepareDebugMenu(menu: Menu) {
        val isOAuthAccount = account?.incomingServerSettings?.authenticationType == AuthType.XOAUTH2
        menu.findItem(R.id.debug_invalidate_access_token_local).isVisible = isOAuthAccount
        menu.findItem(R.id.debug_invalidate_access_token_server).isVisible = isOAuthAccount
        menu.findItem(R.id.debug_force_auth_failure).isVisible = isOAuthAccount
        menu.findItem(R.id.debug_feature_flags).isVisible = true
    }

    fun collapseSearchView() {
        searchView?.let { searchView ->
            searchView.setQuery(null, false)
            searchView.isIconified = true
        }
    }

    private fun selectMenuItem(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.search_remote -> onRemoteSearch()
            R.id.home_settings -> SettingsActivity.launch(requireActivity())
            R.id.set_sort_date -> changeSort(SortType.SORT_DATE)
            R.id.set_sort_arrival -> changeSort(SortType.SORT_ARRIVAL)
            R.id.set_sort_subject -> changeSort(SortType.SORT_SUBJECT)
            R.id.set_sort_sender -> changeSort(SortType.SORT_SENDER)
            R.id.set_sort_flag -> changeSort(SortType.SORT_FLAGGED)
            R.id.set_sort_unread -> changeSort(SortType.SORT_UNREAD)
            R.id.set_sort_attach -> changeSort(SortType.SORT_ATTACHMENT)
            R.id.select_all -> selectAll()
            R.id.mark_all_as_read -> confirmMarkAllAsRead()
            R.id.send_messages -> onSendPendingMessages()
            R.id.empty_spam -> onEmptyFolder(Confirmation.EmptySpam)
            R.id.empty_trash -> onEmptyFolder(Confirmation.EmptyTrash)
            R.id.expunge -> onExpunge()
            R.id.search_everywhere -> onSearchEverywhere()
            else -> return (BuildConfig.FEATURE_DEBUG && selectDebugMenuItem(item)) || super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun selectDebugMenuItem(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.debug_invalidate_access_token_local -> onDebugInvalidateAccessTokenLocal()
            R.id.debug_invalidate_access_token_server -> onDebugInvalidateAccessTokenServer()
            R.id.debug_force_auth_failure -> onDebugForceAuthFailure()
            R.id.debug_feature_flags -> FeatureLauncherActivity.launch(
                context = requireContext(),
                target = FeatureLauncherTarget.SecretDebugSettingsFeatureFlag,
            )

            else -> return false
        }
        return true
    }

    private fun onSearchEverywhere() {
        val searchQuery = requireActivity().intent.getStringExtra(SearchManager.QUERY)

        val searchIntent = Intent(requireContext(), MessageSearchActivity::class.java).apply {
            action = Intent.ACTION_SEARCH
            putExtra(SearchManager.QUERY, searchQuery)

            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        startActivity(searchIntent)
    }

    private fun onSendPendingMessages() {
        account?.id?.let { messagingController.sendPendingMessages(it, null) }
    }

    private fun onDebugInvalidateAccessTokenServer() {
        val uuid = account?.id
        if (!BuildConfig.FEATURE_DEBUG || uuid == null) {
            Toast.makeText(
                requireContext(),
                R.string.debug_invalidate_access_token_unavailable,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        when (val outcome = authDebugActions.invalidateAccessTokenServer(uuid)) {
            is Outcome.Success -> {
                Toast.makeText(
                    requireContext(),
                    R.string.debug_invalidate_access_token_server_done,
                    Toast.LENGTH_SHORT,
                ).show()
            }

            is Outcome.Failure -> {
                when (outcome.error) {
                    is AuthDebugActions.Error.AccountNotFound,
                    is AuthDebugActions.Error.NoOAuthState,
                    -> {
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_invalidate_access_token_unavailable,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }

                    is AuthDebugActions.Error.CannotModifyAccessToken -> {
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_invalidate_access_token_cannot_modify,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }

                    is AuthDebugActions.Error.AlreadyModified -> {
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_invalidate_access_token_already_modified,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun onDebugInvalidateAccessTokenLocal() {
        val accountId = account?.id
        if (!BuildConfig.FEATURE_DEBUG || accountId == null) {
            Toast.makeText(
                requireContext(),
                R.string.debug_invalidate_access_token_unavailable,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        when (val outcome = authDebugActions.invalidateAccessTokenLocal(accountId)) {
            is Outcome.Success -> {
                Toast.makeText(
                    requireContext(),
                    R.string.debug_invalidate_access_token_local_done,
                    Toast.LENGTH_SHORT,
                ).show()
            }

            is Outcome.Failure -> {
                when (outcome.error) {
                    is AuthDebugActions.Error.AccountNotFound,
                    is AuthDebugActions.Error.NoOAuthState,
                    is AuthDebugActions.Error.CannotModifyAccessToken,
                    is AuthDebugActions.Error.AlreadyModified,
                    -> {
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_invalidate_access_token_unavailable,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun onDebugForceAuthFailure() {
        val accountId = account?.id
        if (!BuildConfig.FEATURE_DEBUG || accountId == null) {
            Toast.makeText(requireContext(), R.string.debug_force_auth_failure_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        when (val outcome = authDebugActions.forceAuthFailure(accountId)) {
            is Outcome.Success -> {
                Toast.makeText(requireContext(), R.string.debug_force_auth_failure_done, Toast.LENGTH_SHORT).show()
            }

            is Outcome.Failure -> {
                when (outcome.error) {
                    is AuthDebugActions.Error.AccountNotFound -> Toast.makeText(
                        requireContext(),
                        R.string.debug_force_auth_failure_unavailable,
                        Toast.LENGTH_SHORT,
                    ).show()

                    is AuthDebugActions.Error.NoOAuthState -> {
                        // Clearing is already the desired state; still report done so user knows it's in effect
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_force_auth_failure_done,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }

                    is AuthDebugActions.Error.CannotModifyAccessToken,
                    is AuthDebugActions.Error.AlreadyModified,
                    -> {
                        // Not relevant to this action, but keep exhaustive when; show generic unavailable
                        Toast.makeText(
                            requireContext(),
                            R.string.debug_invalidate_access_token_unavailable,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
    }

    private fun folderFooter(
        frame: InboxSyncStatus.Frame = inboxSyncObservation?.frames?.value ?: inboxSyncFrame,
    ): Int {
        val folder = currentFolder
        return InboxLoading.footer(!initialMessageListLoad, isManualSearch, folder != null,
            account != null, frame.folderBusy, folder?.moreMessages == true)
    }

    private fun updateFooterText(
        frame: InboxSyncStatus.Frame = inboxSyncObservation?.frames?.value ?: inboxSyncFrame,
    ) {
        adapter.updateFooter(when {
            remoteSearch.sending -> getString(R.string.remote_search_sending_query)
            remoteSearch.downloading -> remoteSearchDownloadingText()
            remoteSearch.hasMore -> String.format(
                getString(R.string.load_more_messages_fmt), remoteSearchPages?.limit ?: 0,
            )
            else -> when (folderFooter(frame)) {
                InboxLoading.LOADING -> getString(R.string.status_loading_more)
                InboxLoading.NEXT -> getString(R.string.message_list_load_more_messages_action)
                else -> null
            }
        })
    }

    private fun remoteSearchDownloadingText(): String {
        val total = remoteSearch.total
        val count = remoteSearch.position
        return if (count < total) {
            resources.getQuantityString(R.plurals.remote_search_downloading_limited, count, count, total)
        } else {
            resources.getQuantityString(R.plurals.remote_search_downloading, total, total)
        }
    }

    private fun selectAll() {
        adapter.selectAll()
        updateAfterSelectionChange()
    }

    private fun toggleMessageSelect(messageListItem: MessageListItem) {
        adapter.toggleSelection(messageListItem)
        updateAfterSelectionChange()
    }

    private fun selectMessage(messageListItem: MessageListItem) {
        adapter.selectMessage(messageListItem)
        updateAfterSelectionChange()
    }

    private fun deselectMessage(messageListItem: MessageListItem) {
        adapter.deselectMessage(messageListItem)
        updateAfterSelectionChange()
    }

    private fun isMessageSelected(messageListItem: MessageListItem): Boolean {
        return adapter.isSelected(messageListItem)
    }

    private fun updateAfterSelectionChange() {
        if (adapter.selectedCount == 0) {
            actionMode?.finish()
            actionMode = null
            return
        }

        val current = actionMode
        if (current == null) {
            actionMode = fragmentListener.startSupportActionMode(actionModeCallback)
        } else {
            current.invalidate()
        }
        actionMode?.title = getString(MessageListApiR.string.actionbar_selected, adapter.selectedCount)
    }

    override fun onToggleMessageSelection(item: MessageListItem) {
        toggleMessageSelect(item)
    }

    override fun onSetMessageStarred(item: MessageListItem, starred: Boolean) {
        setFlag(item, Flag.FLAGGED, starred)
    }

    private fun setFlag(messageListItem: MessageListItem, flag: Flag, newState: Boolean) {
        val account = messageListItem.account
        if (showingThreadedList && messageListItem.threadCount > 1) {
            val threadRootId = messageListItem.threadRoot
            messagingController.setFlagForThreads(account.id, listOf(threadRootId), flag, newState)
        } else {
            val messageId = messageListItem.databaseId
            messagingController.setFlag(account.id, listOf(messageId), flag, newState)
        }
    }

    private fun setFlagForSelected(items: List<MessageListItem>, order: LongArray, flag: Flag, newState: Boolean) {
        // Rust returned batch boundaries and row indices, not reconstructed account/message IDs.
        fun row(i: Int) = items[order[i].toInt() and Int.MAX_VALUE]
        var start = 0
        while (start < order.size) {
            val account = row(start).account.id
            val end = (order[start] ushr 32).toInt()
            check(end > start && end <= order.size)
            val threads = order[start].toInt() < 0
            val ids = LongArray(end - start) { i ->
                val item = row(start + i)
                if (threads) item.threadRoot else item.databaseId
            }
            if (threads) messagingController.setFlagForThreads(account, ids.asList(), flag, newState)
            else messagingController.setFlag(account, ids.asList(), flag, newState)
            start = end
        }
    }

    private fun onMove(message: MessageReference) {
        onMove(listOf(message))
    }

    private fun onMove(messages: List<MessageReference>) {
        displayFolderChoice(FolderOperation.MOVE, messages)
    }

    private fun onCopy(message: MessageReference) {
        onCopy(listOf(message))
    }

    private fun onCopy(messages: List<MessageReference>) {
        displayFolderChoice(FolderOperation.COPY, messages)
    }

    private fun displayFolderChoice(operation: FolderOperation, messages: List<MessageReference>) {
        val owner = InboxRefiling.commonAccount(messages) ?: return
        if (!checkCopyOrMovePossible(messages, operation)) return

        // Remember the selected messages so they are available in the registerForActivityResult() callbacks
        val requestId = pendingActions.issue(
            PendingActionKind.picker(operation), InboxPendingActions.Targets(messages, showingThreadedList),
        )

        val first = messages.first()
        val input = ChooseFolderResultContract.Input(
            accountId = owner,
            requestId = requestId,
            currentFolderId = first.folderId.takeIf { folderId -> messages.all { it.folderId == folderId } },
        )
        when (operation) {
            FolderOperation.COPY -> chooseFolderForCopyLauncher.launch(input)
            FolderOperation.MOVE -> chooseFolderForMoveLauncher.launch(input)
        }
    }

    private fun handleChooseFolderResult(reply: ListFolderChoiceContract.Reply, operation: FolderOperation) {
        val destination = reply.selection?.folderId
        val receipt = pendingActions.consume(
            PendingActionKind.picker(operation), reply.requestId, InboxPendingActions.Channel.Picker, destination,
        ) ?: return
        if (receipt.outcome != InboxPendingActions.Outcome.Refile || destination == null) return
        val targets = receipt.request.targets
        copyOrMove(targets.messages, destination, operation, targets.threaded)?.let { owner ->
            lastSelectedFolderStore.set(owner, destination)
        }
    }

    private fun onArchive(message: MessageReference) {
        onArchive(listOf(message))
    }

    private fun onArchive(messages: List<MessageReference>) {
        if (!checkCopyOrMovePossible(messages, FolderOperation.MOVE)) return
        archiveAfterValidation(messages)
    }

    internal fun archiveAfterValidation(messages: List<MessageReference>) {
        if (showingThreadedList) {
            messagingController.archiveThreads(messages)
        } else {
            messagingController.archiveMessages(messages)
        }
    }

    private fun groupMessagesByAccount(
        messages: List<MessageReference>,
    ): Map<LegacyAccount, List<MessageReference>> {
        return messages
            .groupBy { it.accountId }
            .mapNotNull { (accountId, messagesInAccount) ->
                accountManager.findById(accountId)?.let { account -> account to messagesInAccount }
            }
            .toMap()
    }

    private fun onSpam(items: List<MessageListItem>) {
        val messages = items.map { it.messageReference }
        if (interactionSettings.isConfirmSpam) {
            confirmMessageAction(Confirmation.Spam, items, InboxPendingActions.Targets(messages, showingThreadedList))
        } else {
            onSpamConfirmed(messages)
        }
    }

    private fun onSpamConfirmed(messages: List<MessageReference>, threaded: Boolean = showingThreadedList) {
        for ((account, messagesInAccount) in groupMessagesByAccount(messages)) {
            account.spamFolderId?.let { spamFolderId ->
                copyOrMove(messagesInAccount, spamFolderId, FolderOperation.MOVE, threaded)
            }
        }
    }

    private fun checkCopyOrMovePossible(messages: List<MessageReference>, operation: FolderOperation): Boolean {
        val activity = activity ?: return false
        val first = messages.firstOrNull() ?: return false
        val account = accountManager.findById(first.accountId) ?: return false
        val supported = when (operation) {
            FolderOperation.MOVE -> messagingController.isMoveCapable(account.id)
            FolderOperation.COPY -> messagingController.isCopyCapable(account.id)
        }
        if (!supported) return false
        for (message in messages) {
            val eligible = when (operation) {
                FolderOperation.MOVE -> messagingController.isMoveCapable(message)
                FolderOperation.COPY -> messagingController.isCopyCapable(message)
            }
            if (!eligible) {
                Toast.makeText(activity, R.string.move_copy_cannot_copy_unsynced_message, Toast.LENGTH_LONG).show()
                return false
            }
        }
        return true
    }

    private fun copyOrMove(
        messages: List<MessageReference>,
        destinationFolderId: Long,
        operation: FolderOperation,
        threaded: Boolean,
    ): AccountId? {
        val owner = InboxRefiling.commonAccount(messages) ?: return null
        if (!checkCopyOrMovePossible(messages, operation)) return null
        val plan = InboxRefiling.plan(messages, destinationFolderId, operation, threaded) ?: return null
        plan.forEachBatch { source, batch ->
            when (plan.dispatch) {
                InboxRefiling.Dispatch.Move -> messagingController.moveMessages(owner, source, batch, destinationFolderId)
                InboxRefiling.Dispatch.MoveThreads -> messagingController.moveMessagesInThread(owner, source, batch, destinationFolderId)
                InboxRefiling.Dispatch.Copy -> messagingController.copyMessages(owner, source, batch, destinationFolderId)
                InboxRefiling.Dispatch.CopyThreads -> messagingController.copyMessagesInThread(owner, source, batch, destinationFolderId)
            }
        }
        return owner
    }

    private fun onMoveToDraftsFolder(messages: List<MessageReference>) {
        val account = account ?: return
        val previous = pendingActions.currentRequest()
        showOutboxDeliveryActions(messagingController, messages, account.hasDraftsFolder())
        pendingActions.retire(previous)
    }

    override fun doPositiveClick(dialogId: Int, arguments: Bundle) {
        val prompt = Confirmation.fromId(dialogId) ?: return doPositiveClick(dialogId)
        val kind = prompt.kind
        if (kind != null) {
            val receipt = pendingActions.consume(
                kind, arguments.getString(ARG_ACTION_REQUEST_ID), InboxPendingActions.Channel.Positive,
            ) ?: return
            val targets = receipt.request.targets
            when (receipt.outcome) {
                InboxPendingActions.Outcome.Spam -> onSpamConfirmed(targets.messages, targets.threaded)
                InboxPendingActions.Outcome.Delete -> {
                    val activeRevision = activeMessageRevision
                    val surface = recyclerView
                    stagePendingDelete(targets)
                    if (pendingActions.isLatest(receipt.request) && activeMessageRevision == activeRevision &&
                        recyclerView === surface
                    ) {
                        assignActiveMessage(null)
                        if (::adapter.isInitialized) adapter.activeMessage = null
                    }
                }
                else -> Unit
            }
            return
        }
        if (!prompt.snapshotFolder) {
            doPositiveClick(dialogId)
            return
        }
        val accountId = account?.id ?: return
        val folder = currentFolder ?: return
        val scope = arguments.getSerializable(ARG_EMPTY_SCOPE) as? IncomingMailboxScope ?: return
        if (!scope.matches(account ?: return)) return
        val serverId = arguments.getString(ARG_EMPTY_SERVER_ID) ?: return
        if (arguments.getString(ARG_EMPTY_ACCOUNT) != accountId.toString() ||
            arguments.getLong(ARG_EMPTY_FOLDER) != folder.databaseId ||
            serverId != folder.serverId
        ) return
        if (prompt == Confirmation.EmptySpam) {
            messagingController.emptySpam(accountId, folder.databaseId, serverId, scope)
        } else {
            messagingController.emptyTrash(accountId, folder.databaseId, serverId, scope)
        }
    }

    override fun doPositiveClick(dialogId: Int) {
        if ((Confirmation.fromId(dialogId)?.plan ?: 0) and 64 != 0) markAllAsRead()
    }

    // A tokenless callback cannot consume a pending message operation.
    override fun doNegativeClick(dialogId: Int) = Unit

    override fun dialogCancelled(dialogId: Int) = Unit

    override fun doNegativeClick(dialogId: Int, arguments: Bundle) {
        val kind = Confirmation.fromId(dialogId)?.kind ?: return
        val receipt = pendingActions.consume(
            kind, arguments.getString(ARG_ACTION_REQUEST_ID), InboxPendingActions.Channel.Negative,
        ) ?: return
        if (receipt.outcome == InboxPendingActions.Outcome.RestoreSwipe) {
            resetSwipedView(receipt.request.targets.messages.first())
        }
    }

    override fun dialogCancelled(dialogId: Int, arguments: Bundle) = doNegativeClick(dialogId, arguments)

    private fun resetSwipedView(messageReference: MessageReference) {
        val recyclerView = this.recyclerView ?: return
        val itemTouchHelper = this.itemTouchHelper ?: return

        adapter.getItem(messageReference)?.let { messageListItem ->
            recyclerView.findViewHolderForItemId(messageListItem.uniqueId)?.let { viewHolder ->
                itemTouchHelper.stopSwipe(viewHolder)
                notifyItemChanged(messageListItem)
            }
        }
    }

    private fun checkMail() {
        if (homeRefreshInProgress) return
        val surface = swipeRefreshLayout ?: return
        val receipt = object : (Boolean) -> Unit {
            override fun invoke(success: Boolean) {
                surface.post {
                    if (homeRefreshReceipt !== this || swipeRefreshLayout !== surface) return@post
                    homeRefreshReceipt = null
                    surface.isRefreshing = false
                    folderProjections?.schedule()
                    if (!success) {
                        Toast.makeText(surface.context, R.string.message_list_sync_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        // A pull can complete inline. Use its already-required callback as the receipt.
        homeRefreshReceipt = receipt
        folderProjections?.interrupt()
        if (homeRefreshReceipt !== receipt || swipeRefreshLayout !== surface) return
        homeMailSynchronizer.synchronize(
            accountIds = accountIds.toSet(),
            role = localSearch.unifiedFolderRole,
            remoteFolders = remoteFolderTargets,
            listener = null,
            onFinished = receipt,
        )
    }

    override fun onStop() {
        clearPressedDocument()
        retireRemoteSearch(destroyingView = false)
        super.onStop()
    }

    private fun retireRemoteSearch(destroyingView: Boolean) {
        val pending = remoteSearch.pending
        if (!pending && !destroyingView) return
        val request = remoteSearchRequest
        remoteSearchRequest = null
        // Completed window evidence belongs to the logical fragment, not this view.
        if (pending) {
            remoteSearch.discard()
            cancelRemoteSearchFuture(request?.future)
        }
        if (destroyingView) {
            fragmentListener.setRemoteMessageListProgressEnabled(this, false)
            return
        }
        val surface = swipeRefreshLayout ?: return
        fun ownsView() = surface === swipeRefreshLayout && fragmentListener.ownsMessageList(this)
        if (!ownsView()) return
        surface.isRefreshing = false
        if (!ownsView()) return
        surface.isEnabled = isPullToRefreshAllowed
        if (!ownsView()) return
        updateFooterText()
        publishRemoteSearchProgress(false, ::ownsView)
        if (ownsView()) legacyViewModel.getMessageListLiveData().value?.let(::updateEmptyState)
    }

    private fun publishRemoteSearchProgress(busy: Boolean, stillCurrent: () -> Boolean) {
        if (!stillCurrent()) return
        if (!busy && isShowingUnsyncedFolders) loadMessageList(forceUpdate = true)
        if (stillCurrent()) fragmentListener.setRemoteMessageListProgressEnabled(this, busy)
    }

    private fun cancelRemoteSearchFuture(future: Future<*>?) {
        try {
            future?.cancel(true)
        } catch (_: RuntimeException) {
            logger.warn(logTag) { "Could not cancel the remote search" }
        }
    }

    fun openMessage(messageReference: MessageReference) {
        fragmentListener.openMessage(messageReference)
    }

    fun onReverseSort() {
        changeSort(sortType)
    }

    private val selectedMessage: MessageReference?
        get() = selectedMessageListItem?.messageReference

    private val selectedMessageListItem: MessageListItem?
        get() {
            val recyclerView = recyclerView ?: return null
            val focusedView = recyclerView.focusedChild ?: return null
            val viewHolder = recyclerView.findContainingViewHolder(focusedView) as? NativeMessageViewHolder ?: return null
            val bound = viewHolder.actionableItem ?: return null
            return adapter.currentItem(bound)
        }

    fun onDelete() = onFocusedAction(InboxSelection.Action.Delete)

    fun toggleMessageSelect() {
        selectedMessageListItem?.let { messageListItem ->
            toggleMessageSelect(messageListItem)
        }
    }

    internal fun onFocusedAction(request: InboxSelection.Action) {
        selectedMessageListItem?.let { performRowAction(request, it, requireFocus = true) }
    }

    private fun resolveRowAction(request: InboxSelection.Action, row: MessageListItem, outbox: Boolean) =
        InboxSelection.singleRowAction(request, row, outbox) { id -> refileCapabilities(id, row.folderId, request) }

    private fun performRowAction(request: InboxSelection.Action, row: MessageListItem, requireFocus: Boolean = false) {
        val generation = adapter.groupingGeneration
        val grouped = showingThreadedList
        val outbox = isOutbox
        val action = resolveRowAction(request, row, outbox)
        // A capability lookup can outlive the binding that requested it.
        if (action == null || adapter.groupingGeneration != generation || showingThreadedList != grouped || isOutbox != outbox) return
        val current = if (requireFocus) selectedMessageListItem else adapter.currentItem(row)
        if (current !== row) return
        when (action) {
            InboxSelection.Action.Read, InboxSelection.Action.Unread -> setFlag(row, Flag.SEEN, action == InboxSelection.Action.Read)
            InboxSelection.Action.Flag, InboxSelection.Action.Unflag -> setFlag(row, Flag.FLAGGED, action == InboxSelection.Action.Flag)
            InboxSelection.Action.Move -> onMove(row.messageReference)
            InboxSelection.Action.Copy -> onCopy(row.messageReference)
            InboxSelection.Action.Archive -> onArchive(row.messageReference)
            InboxSelection.Action.Spam -> onSpam(listOf(row))
            InboxSelection.Action.Delete -> onDelete(listOf(row))
            else -> Unit
        }
    }

    val isOutbox: Boolean
        get() = currentFolder?.isOutbox == true

    private val isInbox: Boolean
        get() = isSpecialFolder(account?.inboxFolderId)

    private val isArchiveFolder: Boolean
        get() = isSpecialFolder(account?.archiveFolderId)

    private val isSpamFolder: Boolean
        get() = isSpecialFolder(account?.spamFolderId)

    private fun isSpecialFolder(specialFolderId: Long?): Boolean {
        val folderId = specialFolderId ?: return false
        val currentFolder = currentFolder ?: return false
        return currentFolder.databaseId == folderId
    }

    private val isRemoteFolder: Boolean
        get() {
            if (localSearch.isManualSearch || isOutbox) return false

            val accountId = account?.id
            return if (accountId == null || !messagingController.isMoveCapable(accountId)) {
                // For POP3 accounts only the Inbox is a remote folder.
                isInbox
            } else {
                true
            }
        }

    private val isManualSearch: Boolean
        get() = localSearch.isManualSearch

    private fun shouldShowExpungeAction(): Boolean {
        val account = this.account ?: return false
        return account.expungePolicy == Expunge.EXPUNGE_MANUALLY && messagingController.supportsExpunge(account.id)
    }

    private fun onRemoteSearch() {
        if (refreshAction() != InboxLoading.SEARCH) return
        // Remote search is useless without the network.
        if (hasConnectivity == true) {
            onRemoteSearchRequested()
        } else {
            Toast.makeText(activity, getText(R.string.remote_search_unavailable_no_network), Toast.LENGTH_SHORT).show()
        }
    }

    fun onSearchRequested(query: String): Boolean {
        val folderId = currentFolder?.databaseId
        return fragmentListener.startSearch(query, account?.id, folderId)
    }

    private var listUpdate: Job? = null

    private fun setMessageList(messageListInfo: MessageListInfo) {
        // The retained LiveData may replay the previous window's rows before its new query finishes.
        if (messageListInfo === cachedListBeforeSelectionRestore) return
        val list = recyclerView ?: return
        val syncOwner = inboxSyncObservation
        val revision = legacyViewModel.rowsRevision(messageListInfo)
        cachedListBeforeSelectionRestore = null
        listUpdate?.cancel()
        val messageListItems = messageListInfo.messageListItems
        if (isThreadDisplay && messageListItems.isEmpty() && legacyViewModel.ownsRowsRevision(revision)) {
            goBack()
            return
        }

        val rows = messageListItems.toViewItems(featureFlagProvider)
        listUpdate = viewLifecycleOwner.lifecycleScope.launch {
            val committed = adapter.submitMessages(
                rows,
                threaded = messageListInfo.showingThreadedList,
                hasUnsyncedFolders = messageListInfo.hasUnsyncedFolders,
            )
            if (committed && recyclerView === list) {
                displayCommittedList(messageListInfo, syncOwner, revision)
            }
        }
    }

    private fun displayCommittedList(
        messageListInfo: MessageListInfo,
        syncOwner: InboxSyncStatus.Observation?,
        rowsRevision: Long,
    ) {
        val messageListItems = messageListInfo.messageListItems
        hasRemoteFolders = messageListInfo.hasRemoteFolders
        remoteFolderTargets = messageListInfo.remoteFolderTargets
        swipeRefreshLayout?.let { swipeRefreshLayout ->
            val allowed = isPullToRefreshAllowed
            if (!allowed && !homeRefreshInProgress) swipeRefreshLayout.isRefreshing = false
            swipeRefreshLayout.isEnabled = allowed
        }

        if (isThreadDisplay) {
            if (messageListItems.isNotEmpty()) {
                val strippedSubject = messageListItems.first().subject?.let { Utility.stripSubject(it) }
                threadTitle = if (strippedSubject.isNullOrEmpty()) {
                    getString(R.string.general_no_subject)
                } else {
                    strippedSubject
                }
                updateTitle()
            } else {
                // TODO: empty thread view -> return to full message list
            }
        }

        updateEmptyState(messageListInfo)
        publishFolderProjections(messageListInfo)

        rememberedSelected?.let {
            rememberedSelected = null
            adapter.restoreSelection(it)
        }

        messageListItems.mapTo(mutableSetOf()) { it.account.id }
            .forEach { accountId -> messagingController.checkAuthenticationProblem(accountId) }

        resetActionMode()

        invalidateMenu()

        if (initialMessageListLoad) {
            // Tells the system the message list is shown, so startup benchmarks can measure the time to full display.
            activity?.reportFullyDrawn()
        }
        initialMessageListLoad = false

        currentFolder?.let { currentFolder ->
            currentFolder.moreMessages = messageListInfo.hasMoreMessages
            updateFooterText()
        }
        if (syncOwner != null && inboxSyncObservation === syncOwner && legacyViewModel.ownsRowsRevision(rowsRevision)) {
            committedInboxRowsRevision = rowsRevision
            committedInboxRowsEmptyUnsynced = messageListItems.isEmpty() && messageListInfo.hasUnsyncedFolders
            // An actual in-scope sync can finish without changing any observed rows.
            reloadUnsyncedAfterSync()
        }
    }

    private fun publishFolderProjections(info: MessageListInfo) {
        if (isManualSearch || isThreadDisplay || isRemoteSearch || (!isSingleFolderMode && !isUnifiedFoldersView)) return
        val list = recyclerView ?: return
        val preparation = folderProjections ?: FolderProjectionPreparation(list, requireActivity(),
            viewLifecycleOwner.lifecycleScope, readerLoaderFactory, pressedConfig) {
            isResumed && isActive && activeMessage == null && recyclerView === list &&
                adapter.selectedCount == 0 && heldPressCancellation == null && isSearchViewCollapsed() && !homeRefreshInProgress
        }.also { created ->
            folderProjections = created
            networkSettings.getConfigFlow().map { it.storageLimits.value(StorageLimitKey.RENDERED_MESSAGES) }
                .distinctUntilChanged().onEach { created.limitChanged(it * 1048576L) }.launchIn(viewLifecycleOwner.lifecycleScope)
        }
        val folder = currentFolder?.databaseId?.takeIf { isSingleFolderMode }
        preparation.publish(info, account?.id?.toString(), folder)
    }

    private fun showLoadFailure(failed: Boolean) {
        val root = view ?: return
        root.findViewById<View>(R.id.message_list_load_error_panel).isVisible = failed
        if (failed) {
            root.findViewById<View>(R.id.message_list_retry).isEnabled = true
            isShowingUnsyncedFolders = false
            emptyView?.isVisible = false
        }
    }

    private fun updateEmptyState(messageListInfo: MessageListInfo) {
        if (legacyViewModel.loadFailed.value == true) return
        val isEmpty = messageListInfo.messageListItems.isEmpty()
        isShowingUnsyncedFolders = isEmpty && messageListInfo.hasUnsyncedFolders

        // Results of a running remote search are still to come
        val isShowingEmptyState = isEmpty && !remoteSearch.pending

        val emptyView = emptyView ?: return
        emptyView.isVisible = isShowingEmptyState
        if (!isShowingEmptyState) return

        val emptyState = MessageListEmptyState.of(
            isSearch = isManualSearch,
            hasUnsyncedFolders = messageListInfo.hasUnsyncedFolders,
            isPullToSyncAllowed = !isManualSearch && refreshAction() == InboxLoading.SYNC,
        )
        emptyView.findViewById<TextView>(R.id.message_list_empty_message).setText(emptyState.messageResId)
        emptyView.findViewById<TextView>(R.id.message_list_empty_hint).apply {
            isVisible = emptyState.hintResId != null
            emptyState.hintResId?.let(::setText)
        }
    }

    private fun resetActionMode() {
        if (!isResumed) return

        if (!isActive || adapter.selected.isEmpty()) {
            actionMode?.finish()
            actionMode = null
            return
        }

        updateAfterSelectionChange()
    }

    fun finishActionMode() {
        actionMode?.finish()
    }

    fun setActiveMessage(messageReference: MessageReference?) {
        assignActiveMessage(messageReference)
        if (messageReference == null) folderProjections?.schedule() else folderProjections?.interrupt()

        rememberSortOverride(messageReference)

        // Reload message list with modified query that always includes the active message
        if (isAdded) {
            loadMessageList()
        }

        // Redraw list immediately
        if (::adapter.isInitialized) {
            adapter.activeMessage = activeMessage

            if (messageReference != null && activeMessage == messageReference) {
                scrollToMessage(messageReference)
            }
        }
    }

    internal fun rememberReaderRowFocus() {
        keyboardReaderOrigin = activeMessage.takeIf { recyclerView?.isInTouchMode == false }
    }

    fun onFullyActive(restoreKeyboardFocus: Boolean = true) {
        folderProjections?.schedule()
        maybeShowFloatingActionButton()
        if (!restoreKeyboardFocus) return
        val origin = keyboardReaderOrigin ?: return
        keyboardReaderOrigin = null
        val list = recyclerView ?: return
        if (list.isInTouchMode || !list.isShown) return
        val position = adapter.getPosition(origin) ?: return
        if (list.findViewHolderForAdapterPosition(position) == null) list.scrollToPosition(position)
        list.doOnPreDraw {
            if (!isActive || !list.isShown || list.isInTouchMode) return@doOnPreDraw
            val current = adapter.getPosition(origin) ?: return@doOnPreDraw
            val holder = list.findViewHolderForAdapterPosition(current) as? NativeMessageViewHolder
            holder?.restoreKeyboardFocus(origin)
        }
    }

    private fun maybeShowFloatingActionButton() {
        composeFabRequested = true
        updateComposeFabVisibility()
    }

    private fun maybeHideFloatingActionButton() {
        composeFabRequested = false
        updateComposeFabVisibility()
    }

    private fun updateComposeFabVisibility() {
        floatingActionButton?.isVisible = composeFabRequested
    }

    // Reader paging keeps the original flags, not the most recent live values.
    // Publish a new snapshot only when Rust changes a pin, never mutate an in-flight query.
    private fun rememberSortOverride(messageReference: MessageReference?) {
        if (messageReference == null) {
            legacyViewModel.messageSortOverrides = emptyMap()
            return
        }
        if (!::adapter.isInitialized) return
        val pins = legacyViewModel.messageSortOverrides
        val action = InboxSort.pin(sortType, pins.size, messageReference in pins)
        if (action == InboxSort.KEEP) return
        val row = adapter.getItem(messageReference) ?: return
        legacyViewModel.messageSortOverrides = LinkedHashMap(pins).apply {
            if (action == InboxSort.EVICT) remove(keys.first())
            put(messageReference, remove(messageReference) ?: MessageSortOverride(row.isRead, row.isStarred))
        }
    }

    private fun scrollToMessage(messageReference: MessageReference) {
        val recyclerView = recyclerView ?: return
        val messageListItem = adapter.getItem(messageReference) ?: return
        val position = adapter.getPosition(messageListItem) ?: return

        val linearLayoutManager = recyclerView.layoutManager as LinearLayoutManager
        val firstVisiblePosition = linearLayoutManager.findFirstCompletelyVisibleItemPosition()
        val lastVisiblePosition = linearLayoutManager.findLastCompletelyVisibleItemPosition()
        if (position !in firstVisiblePosition..lastVisiblePosition) {
            recyclerView.smoothScrollToPosition(position)
        }
    }

    private val isMarkAllAsReadSupported: Boolean
        get() = isSingleAccountMode && isSingleFolderMode && !isOutbox

    private fun confirmMarkAllAsRead() {
        if (interactionSettings.isConfirmMarkAllRead) {
            showDialog(Confirmation.ReadAll)
        } else {
            markAllAsRead()
        }
    }

    private fun markAllAsRead() {
        if (isMarkAllAsReadSupported) {
            account?.id?.let { messagingController.markAllMessagesRead(it, currentFolder!!.databaseId) }
        }
    }

    private fun invalidateMenu() {
        activity?.invalidateMenu()
    }

    private fun refreshAction(): Int {
        // Avoid querying protocol capabilities for unrelated account scopes.
        val push = isManualSearch && !isRemoteSearch && isSingleFolderMode &&
            account?.id?.let { messagingController.isPushCapable(it) } == true
        val supported = !isManualSearch && accountIds.isNotEmpty() &&
            (allAccounts || !isSingleAccountMode || !isSingleFolderMode || isRemoteFolder)
        return InboxLoading.refresh(isManualSearch, isRemoteSearch, isSingleFolderMode,
            accountIds.isNotEmpty(), push, supported, hasRemoteFolders)
    }

    private val isPullToRefreshAllowed: Boolean
        get() = refreshAction() != 0

    private fun swipeEffect(action: SwipeAction, item: MessageListItem) =
        SwipePolicy.effectFor(action, isOutbox, item.folderId == item.account.archiveFolderId)

    private val swipeListener = object : MessageListSwipeListener {
        override fun onSwipeStarted(item: MessageListItem, action: SwipeAction) {
            swipeRefreshLayout?.isEnabled = false
            if (isMessageSelected(item) && action != SwipeAction.ToggleSelection) {
                deselectMessage(item)
            }
        }

        override fun onSwipeActionChanged(item: MessageListItem, action: SwipeAction, initiallySelected: Boolean) {
            if (action == SwipeAction.ToggleSelection) {
                if (initiallySelected && !isMessageSelected(item)) {
                    selectMessage(item)
                }
            } else if (isMessageSelected(item)) {
                deselectMessage(item)
            }
        }

        override fun onSwipeAction(item: MessageListItem, action: SwipeAction) {
            when (val effect = swipeEffect(action, item)) {
                SwipePolicy.NONE -> Unit
                SwipePolicy.TOGGLE_SELECTION -> toggleMessageSelect(item)
                SwipePolicy.ARCHIVE_UNAVAILABLE ->
                    NativeNotice
                        .make(
                            requireNotNull(view),
                            R.string.archiving_not_available_for_this_account,
                            NativeNotice.LENGTH_LONG,
                        )
                        .show()

                SwipePolicy.SETUP_ARCHIVE -> setupArchiveFolderDialogFragmentFactory.show(
                    accountUuid = item.account.id.toString(),
                    fragmentManager = parentFragmentManager,
                )

                else -> {
                    val request = InboxSelection.command(effect) ?: return
                    if (request == InboxSelection.Action.Move) {
                        val generation = adapter.groupingGeneration
                        resetSwipedView(item.messageReference)
                        // The stop callback may replace the row or grouping before the chooser opens.
                        if (adapter.groupingGeneration != generation || adapter.currentItem(item) !== item) return
                    }
                    performRowAction(request, item)
                }
            }
        }

        override fun onSwipeEnded(restoreSelection: MessageListItem?) {
            swipeRefreshLayout?.isEnabled = isPullToRefreshAllowed
            if (restoreSelection != null && !isMessageSelected(restoreSelection)) {
                selectMessage(restoreSelection)
            }
        }

        override fun resetObsoleteSwipe(holder: RecyclerView.ViewHolder) {
            if (holder.itemView.parent === recyclerView && recyclerView != null) itemTouchHelper?.stopSwipe(holder)
        }
    }

    private fun notifyItemChanged(item: MessageListItem) {
        val position = adapter.getPosition(item) ?: return
        adapter.notifyItemChanged(position)
    }

    private val swipeActionSupportProvider = SwipeActionSupportProvider { item, action ->
        when (val effect = swipeEffect(action, item)) {
            SwipePolicy.NONE -> false
            SwipePolicy.TOGGLE_SELECTION, SwipePolicy.ARCHIVE_UNAVAILABLE, SwipePolicy.SETUP_ARCHIVE -> true
            else -> InboxSelection.command(effect)?.let { resolveRowAction(it, item, isOutbox) } != null
        }
    }

    override fun filterInAppNotificationEvents(notification: InAppNotification): Boolean {
        val accountId = notification.accountId
        return notification !is SentFolderNotFoundNotification &&
            accountId != null &&
            accountId in accountIds
    }

    override fun onNotificationActionClicked(action: NotificationAction) = onNotificationActionClick(action)

    override fun onNotificationActionClick(action: NotificationAction) {
        when (action) {
            is NotificationAction.UpdateIncomingServerSettings ->
                FeatureLauncherActivity.launch(
                    context = requireContext(),
                    target = FeatureLauncherTarget.AccountEditIncomingSettings(action.accountId),
                )

            is NotificationAction.UpdateOutgoingServerSettings ->
                FeatureLauncherActivity.launch(
                    context = requireContext(),
                    target = FeatureLauncherTarget.AccountEditOutgoingSettings(action.accountId),
                )

            is NotificationAction.OpenNotificationCentre ->
                errorNotificationsDialogFragmentFactory.show(fragmentManager = childFragmentManager)

            else -> Unit
        }
    }

    private class RemotePageWindow(val page: SearchPage, val limit: Int) {
        var submitting = false
    }

    /** Controller callbacks are bound to one exact view and mailbox. */
    private inner class RemoteSearchRequest(
        private val surface: SwipeRefreshLayout,
        private val accountId: AccountId,
        private val folderId: Long,
    ) : SimpleMessagingListener() {
        var future: Future<*>? = null
        private var loadingPages = 0
        // Search failure and its finally callback are on the same controller worker.
        private var failed = false

        fun isCurrent(): Boolean = remoteSearchRequest === this && swipeRefreshLayout === surface &&
            account?.id == accountId && currentFolder?.databaseId == folderId &&
            fragmentListener.ownsMessageList(this@LegacyMessageListFragment)

        private fun postCurrent(block: () -> Unit) {
            surface.post { if (isCurrent()) block() }
        }

        override fun remoteSearchStarted(folderId: Long) {
            if (folderId != this.folderId) return
            postCurrent {
                if (remoteSearch.started()) presentProgress(true)
            }
        }

        override fun remoteSearchServerQueryComplete(folderId: Long, numResults: Int, maxResults: Int) {
            if (folderId != this.folderId) return
            postCurrent {
                if (remoteSearch.downloading(numResults, maxResults)) {
                    presentProgress(true)
                    if (isCurrent()) updateTitle()
                }
            }
        }

        override fun remoteSearchFailed(folderServerId: String?, err: String?) {
            failed = true
        }

        override fun remoteSearchFinished(
            folderId: Long, numResults: Int, maxResults: Int, extraResults: List<String>?,
        ) {
            if (folderId != this.folderId) return
            val page = (extraResults as? SearchPage)?.takeIf {
                it.account == accountId.toString() && it.folderId == this.folderId
            }
            val success = !failed && (extraResults.isNullOrEmpty() || page != null)
            postCurrent { finish(page, maxResults, success) }
        }

        fun finish(page: SearchPage?, maximum: Int, success: Boolean) {
            if (!isCurrent() || !remoteSearch.finish(page?.size ?: 0)) return
            future = null
            remoteSearchPages = page?.takeIf { it.isNotEmpty() }?.let { RemotePageWindow(it, maximum) }
            surface.isRefreshing = false
            presentProgress(loadingPages > 0)
            if (!isCurrent()) return
            legacyViewModel.getMessageListLiveData().value?.let(::updateEmptyState)
            if (!success && isCurrent()) {
                Toast.makeText(surface.context, R.string.remote_search_error, Toast.LENGTH_LONG).show()
            }
        }

        fun loadNext(window: RemotePageWindow, limit: Int) {
            if (window.submitting || remoteSearchPages !== window || !isCurrent()) return
            val preview = remoteSearch.previewPage(window.page.size, limit) ?: return
            // Keep account, folder and UIDVALIDITY evidence on the actual platform slice.
            val slice = window.page.subList(preview.start, preview.end)
            window.submitting = true
            try {
                messagingController.loadSearchResults(accountId, folderId, slice, pageListener())
                // The executor accepted the page. Only its exact logical window may record that.
                if (remoteSearchPages !== window || !remoteSearch.commitPage(preview)) return
                if (!remoteSearch.hasMore) remoteSearchPages = null
            } catch (_: RejectedExecutionException) {
                logger.warn(logTag) { "Could not queue remote search page" }
                return
            } finally {
                window.submitting = false
            }
            if (isCurrent()) updateFooterText()
        }

        private fun pageListener() = object : SimpleMessagingListener() {
            private var running = false
            private var completed = false

            override fun enableProgressIndicator(enable: Boolean) {
                postCurrent {
                    if (completed) return@postCurrent
                    if (!enable) completed = true
                    if (running == enable) return@postCurrent
                    running = enable
                    loadingPages += if (enable) 1 else -1
                    publishRemoteSearchProgress(loadingPages > 0, ::isCurrent)
                }
            }
        }

        private fun presentProgress(busy: Boolean) {
            if (!isCurrent()) return
            updateFooterText()
            publishRemoteSearchProgress(busy, ::isCurrent)
        }
    }

    private fun refileCapabilities(id: AccountId, source: Long? = null, action: InboxSelection.Action? = null): Long {
        val owner = accountManager.findById(id) ?: return 0L
        var flags = 0L
        if (action != InboxSelection.Action.Copy && messagingController.isMoveCapable(id)) {
            flags = flags or InboxSelection.CAN_MOVE
        }
        if ((action == null || action == InboxSelection.Action.Copy) && messagingController.isCopyCapable(id)) {
            flags = flags or InboxSelection.CAN_COPY
        }
        if ((action == null || action == InboxSelection.Action.Archive) && owner.hasArchiveFolder() && owner.archiveFolderId != source) {
            flags = flags or InboxSelection.HAS_ARCHIVE
        }
        if (action == null || action == InboxSelection.Action.Spam) {
            val destination = owner.spamFolderId
            if (destination != null && destination != source) flags = flags or InboxSelection.HAS_SPAM
        }
        return flags
    }

    internal inner class ActionModeCallback : ActionMode.Callback {
        private fun commands(rows: List<MessageListItem>, flagOrder: LongArray? = null): Int = InboxSelection.actions(
            rows, adapter.selectableRowCount, showingThreadedList, isSingleAccountMode,
            isOutbox, isArchiveFolder, isSpamFolder, flagOrder,
        ) { id -> refileCapabilities(id) }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val mask = commands(adapter.selectedMessages)
            for (action in InboxSelection.Action.entries) {
                val item = menu.findItem(action.menuId)
                val enabled = mask and action.bit != 0
                if (action == InboxSelection.Action.SelectAll) item.isEnabled = enabled else item.isVisible = enabled
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            adapter.clearSelected()
        }

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.message_list_context_menu, menu)
            menu.findItem(R.id.move_to_drafts).setTitle(R.string.outbox_delivery_title)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = InboxSelection.Action.entries.firstOrNull { it.menuId == item.itemId } ?: return false
            val revision = adapter.selectionRevision
            val rows = adapter.selectedMessages
            val flag = when (action) {
                InboxSelection.Action.Read, InboxSelection.Action.Unread -> Flag.SEEN
                InboxSelection.Action.Flag, InboxSelection.Action.Unflag -> Flag.FLAGGED
                else -> null
            }
            val order = flag?.let { LongArray(rows.size) }
            val mask = commands(rows, order)
            if (mask and action.bit == 0 || revision != adapter.selectionRevision) return false

            fun references() = rows.map { it.messageReference }
            var plainTarget: MessageReference? = null
            when (action) {
                InboxSelection.Action.Plain -> {
                    plainTarget = rows.single().messageReference
                    clearPressedDocument()
                }
                InboxSelection.Action.Delete -> onDelete(rows)
                InboxSelection.Action.Read, InboxSelection.Action.Unread, InboxSelection.Action.Flag, InboxSelection.Action.Unflag ->
                    setFlagForSelected(rows, checkNotNull(order), checkNotNull(flag),
                        action == InboxSelection.Action.Read || action == InboxSelection.Action.Flag)
                InboxSelection.Action.SelectAll -> selectAll()
                InboxSelection.Action.Archive -> onArchive(references())
                InboxSelection.Action.Spam -> onSpam(rows)
                InboxSelection.Action.Move -> onMove(references())
                InboxSelection.Action.Copy -> onCopy(references())
                InboxSelection.Action.Drafts -> onMoveToDraftsFolder(references())
            }
            if (mask and (action.bit shl 12) != 0) mode.finish()
            plainTarget?.let { fragmentListener.openMessageAsPlainText(it) }
            return true
        }
    }

    @Suppress("detekt.UnnecessaryAnnotationUseSiteTarget") // https://github.com/detekt/detekt/issues/8212
    private enum class Error(@param:StringRes val errorText: Int) {
        FolderNotFound(R.string.message_list_error_folder_not_found),
    }

    companion object {
        fun newInstance(
            search: LocalMessageSearch,
            isThreadDisplay: Boolean,
            threadedList: Boolean,
            allowThreading: Boolean = !isThreadDisplay,
        ): LegacyMessageListFragment {
            val searchBytes = LocalMessageSearchSerializer.serialize(search)

            return LegacyMessageListFragment().apply {
                arguments = Bundle().apply {
                    putByteArray(ARG_SEARCH, searchBytes)
                    putBoolean(ARG_IS_THREAD_DISPLAY, isThreadDisplay)
                    putBoolean(ARG_THREADED_LIST, threadedList && allowThreading && !isThreadDisplay)
                    putBoolean(ARG_ALLOW_THREADING, allowThreading)
                }
            }
        }

        private const val ARG_SEARCH = "searchObject"
        private const val ARG_THREADED_LIST = "showingThreadedList"
        private const val ARG_ALLOW_THREADING = "allowThreading"
        private const val ARG_IS_THREAD_DISPLAY = "isThreadedDisplay"

        private const val ARG_EMPTY_SCOPE = "emptyMailboxScope"
        private const val ARG_EMPTY_ACCOUNT = "emptyAccount"
        private const val ARG_EMPTY_FOLDER = "emptyFolder"
        private const val ARG_EMPTY_SERVER_ID = "emptyServerId"
        private const val ARG_ACTION_REQUEST_ID = "inboxActionRequestId"
        private const val STATE_ACTIVE_MESSAGE = "activeMessage"
        private const val STATE_REMOTE_SEARCH_PERFORMED = "remoteSearchPerformed"
        private const val STATE_SEARCH_VIEW_QUERY = "searchViewQuery"
        private const val STATE_SEARCH_VIEW_ICONIFIED = "searchViewIconified"
        private const val STATE_SEARCH_INPUT = "searchInput"
    }
}

internal fun List<MessageListItem>.toViewItems(
    featureFlags: FeatureFlagProvider,
): List<MessageListViewItem> = buildList {
    if (featureFlags.provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS).isEnabled()) {
        add(MessageListViewItem.InAppNotificationBannerList)
    }
    // Keep a frozen publication even if the loader later reuses the source list.
    this@toViewItems.forEach { add(it) }
}
