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
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerRegistry
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.compat.ui.utils.itemtouchhelper.ItemTouchHelper
import app.smallthings.email.compat.ui.utils.linearlayoutmanager.LinearLayoutManager
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.activity.FolderInfoHolder
import app.smallthings.email.legacy.activity.MessageSearchActivity
import app.smallthings.email.legacy.activity.misc.ContactPicture
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.controller.HomeMailSynchronizer
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.legacy.helper.mapToSet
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
import kotlin.time.ExperimentalTime
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import androidx.annotation.GuardedBy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.network.ConnectivityManager
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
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

const val MAXIMUM_MESSAGE_SORT_OVERRIDES = 3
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
    private val featureThemeProvider: FeatureThemeProvider by inject()
    private val sortTypeToastProvider: SortTypeToastProvider by inject()
    private val folderNameFormatter: FolderNameFormatter by inject { parametersOf(requireContext()) }
    private val messagingController: MessagingControllerWrapper by inject()
    private val homeMailSynchronizer: HomeMailSynchronizer by inject()
    private val messagingControllerRegistry: MessagingControllerRegistry by inject()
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

    private val handler = MessageListHandler(this)
    private val activityListener = MessageListActivityListener()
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
    private var itemTouchHelper: ItemTouchHelper? = null
    private var remoteFolderTargets = emptyMap<AccountId, Long>()
    private var homeRefreshInProgress = false
    private var swipeRefreshLayout: SwipeRefreshLayout? = null
    private var floatingActionButton: NativeComposeButton? = null
    private var composeFabRequested = true
    private var emptyView: View? = null
    private var isShowingUnsyncedFolders = false

    // Updated with each loaded message list. A unified folder of local-only folders, like the outbox, has nothing
    // to sync.
    private var hasRemoteFolders = true

    private lateinit var adapter: MessageListAdapter

    private var searchView: NativeSearchView? = null
    private var initialSearchViewQuery: String? = null
    private var initialSearchViewIconified = true

    private lateinit var accountIds: Array<AccountId>
    private var accounts: List<LegacyAccount> = emptyList()

    private var account: LegacyAccount? = null

    private var currentFolder: FolderInfoHolder? = null
    private var remoteSearchFuture: Future<*>? = null
    private var extraSearchResults: List<String>? = null
    private var threadTitle: String? = null
    private var allAccounts = false
    private var sortType = SortType.SORT_DATE
    private var sortAscending = true
    private var sortDateAscending = false
    private var actionMode: ActionMode? = null
    private var hasConnectivity: Boolean? = null
    private var isShowFloatingActionButton: Boolean = true

    /**
     * Relevant messages for the current context when we have to remember the chosen messages
     * between user interactions (e.g. selecting a folder for move operation).
     */
    private data class PendingMessageAction(
        val messages: List<MessageReference>, val threaded: Boolean, val deleteRowIds: List<Long>? = null,
        val deleteUidValidities: List<Long>? = null,
        val folderOperation: FolderOperation? = null,
        val folderRequestId: String? = null,
    )
    private var activeMessages: PendingMessageAction? = null
    private var requestedThreading = false
    private val showingThreadedList: Boolean
        get() = if (::adapter.isInitialized) adapter.committedThreading ?: requestedThreading else requestedThreading
    private var isThreadDisplay = false
    private var activeMessage: MessageReference? = null
    private var rememberedSelected: MessageListSelection? = null
    private var cachedListBeforeSelectionRestore: MessageListInfo? = null
    private var lastMessageClick = 0L

    lateinit var localSearch: LocalMessageSearch
        private set
    var isSingleAccountMode = false
        private set
    private var isSingleFolderMode = false
    private var isRemoteSearch = false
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

    private var messageListSwipeCallback: MessageListSwipeCallback? = null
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

        activeMessages = savedInstanceState.getStringArray(STATE_ACTIVE_MESSAGES)
            ?.let { identities ->
                PendingMessageAction(
                    messages = identities.map { MessageReference.parse(it)!! },
                    threaded = savedInstanceState.getBoolean(STATE_ACTION_THREADED),
                    deleteRowIds = savedInstanceState.getLongArray(STATE_DELETE_ROW_IDS)?.toList(),
                    deleteUidValidities = savedInstanceState.getLongArray(STATE_DELETE_UID_VALIDITIES)?.toList(),
                    folderOperation = FolderOperation.entries.firstOrNull { it.name == savedInstanceState.getString(STATE_FOLDER_OPERATION) },
                    folderRequestId = savedInstanceState.getString(STATE_FOLDER_REQUEST_ID),
                )
            }
        rememberedSelected = legacyViewModel.selectionState.restore(savedInstanceState)
        isRemoteSearch = savedInstanceState.getBoolean(STATE_REMOTE_SEARCH_PERFORMED)
        initialSearchViewQuery = savedInstanceState.getString(STATE_SEARCH_VIEW_QUERY)
        initialSearchViewIconified = savedInstanceState.getBoolean(STATE_SEARCH_VIEW_ICONIFIED, true)
        val messageReferenceString = savedInstanceState.getString(STATE_ACTIVE_MESSAGE)
        activeMessage = MessageReference.parse(messageReferenceString)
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
            contactsPictureLoader = ContactPicture.getContactPictureLoader(),
            listItemListener = this,
            appearance = { rowSettings.forGrouping(showingThreadedList) },
            themeProvider = featureThemeProvider,
            featureFlagProvider = featureFlagProvider,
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
                isEnabled = false
                legacyViewModel.retryMessageList()
            }
        }
        panel.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = panel.context.listDp(8)
        })

        // This needs to be done before loading the message list below
        initializeSortSettings()

        loadMessageList(forceUpdate = cachedListBeforeSelectionRestore != null)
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
            when {
                isRemoteSearchAllowed -> onRemoteSearchRequested()
                isCheckMailAllowed -> checkMail()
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
        isShowFloatingActionButton = generalSettingsManager.getConfig()
            .display
            .inboxSettings
            .isShowComposeButtonOnMessageList
        if (isShowFloatingActionButton) {
            enableFloatingActionButton(view)
        } else {
            disableFloatingActionButton(view)
        }

        initializeFloatingActionButtonInsets(view)
    }

    private fun initializeFloatingActionButtonInsets(view: View) {
        val floatingActionButton = view.findViewById<NativeComposeButton>(R.id.floating_action_button)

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

    private fun enableFloatingActionButton(view: View) {
        val floatingActionButton = view.findViewById<NativeComposeButton>(R.id.floating_action_button)

        ViewCompat.setOnApplyWindowInsetsListener(floatingActionButton) { view, windowInsets ->
            val insets = windowInsets.getInsets(systemBars())
            val margin = resources.getDimensionPixelSize(R.dimen.floatingActionButtonMargin)

            view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = margin + insets.left
                bottomMargin = margin + insets.bottom
                rightMargin = margin + insets.right
            }

            WindowInsetsCompat.CONSUMED
        }

        floatingActionButton.setOnClickListener {
            onCompose()
        }

        this.floatingActionButton = floatingActionButton
        updateComposeFabVisibility()
    }

    private fun disableFloatingActionButton(view: View) {
        val floatingActionButton = view.findViewById<NativeComposeButton>(R.id.floating_action_button)
        floatingActionButton.isGone = true
    }

    private fun initializeRecyclerView(view: View) {
        val recyclerView = view.findViewById<RecyclerView>(R.id.message_list)

        if (!isShowFloatingActionButton) {
            recyclerView.setPadding(0)
        }

        recyclerView.layoutManager = MessageListLayoutManager()
        recyclerView.itemAnimator = MessageListItemAnimator()

        val itemTouchHelper = ItemTouchHelper(
            MessageListSwipeCallback(
                context = requireContext(),
                scope = viewLifecycleOwner.lifecycleScope,
                resourceProvider = SwipeResourceProvider(requireContext()),
                swipeActionSupportProvider = swipeActionSupportProvider,
                swipeActions = buildSwipeActions(viewLifecycleOwner.lifecycleScope),
                adapter = adapter,
                listener = swipeListener,
                accounts = accounts,
            ).also { messageListSwipeCallback = it },
        )
        itemTouchHelper.attachToRecyclerView(recyclerView)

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
            legacyViewModel.messageSortOverrides.toMap(),
        )

        if (forceUpdate) {
            accounts = config.search.getLegacyAccounts(accountManager)
        }

        legacyViewModel.loadMessageList(config, forceUpdate)
    }

    fun folderLoading(folderId: Long, loading: Boolean) {
        currentFolder?.let {
            if (it.databaseId == folderId) {
                it.loading = loading
                updateFooterText()
            }
        }
    }

    fun updateTitle() {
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

    private fun setWindowProgress() {
        var level = 0
        if (currentFolder?.loading == true) {
            val folderTotal = activityListener.getFolderTotal()
            if (folderTotal > 0) {
                level = (MAX_PROGRESS * activityListener.getFolderCompleted() / folderTotal).coerceAtMost(MAX_PROGRESS)
            }
        }

        fragmentListener.setMessageListProgress(level)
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

    fun progress(progress: Boolean) {
        if (!progress) {
            // A sync that finds no messages doesn't change the message list, so reload it to update the empty state.
            if (isShowingUnsyncedFolders) {
                loadMessageList(forceUpdate = true)
            }
        }

        fragmentListener.setMessageListProgressEnabled(progress)
    }

    override fun onFooterClicked() {
        val account = this.account ?: return
        val currentFolder = this.currentFolder ?: return

        if (currentFolder.moreMessages && !localSearch.isManualSearch) {
            val folderId = currentFolder.databaseId
            messagingController.loadMoreMessages(account.id, folderId)
        } else if (isRemoteSearch) {
            val additionalSearchResults = extraSearchResults ?: return
            if (additionalSearchResults.isEmpty()) return

            val loadSearchResults: List<String>

            val limit = account.remoteSearchNumResults
            if (limit in 1 until additionalSearchResults.size) {
                extraSearchResults = additionalSearchResults.subList(limit, additionalSearchResults.size)
                loadSearchResults = additionalSearchResults.subList(0, limit)
            } else {
                extraSearchResults = null
                loadSearchResults = additionalSearchResults
                updateFooterText(null)
            }

            messagingController.loadSearchResults(
                account.id,
                currentFolder.databaseId,
                loadSearchResults,
                activityListener,
            )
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
        recyclerView = null
        messageListSwipeCallback = null
        itemTouchHelper = null
        swipeRefreshLayout = null
        homeRefreshInProgress = false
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
        searchView?.let { searchView ->
            outState.putString(STATE_SEARCH_VIEW_QUERY, searchView.query.toString())
            outState.putBoolean(STATE_SEARCH_VIEW_ICONIFIED, searchView.isIconified)
        }
        outState.putStringArray(
            STATE_ACTIVE_MESSAGES,
            activeMessages?.messages?.map(MessageReference::toIdentityString)?.toTypedArray(),
        )
        activeMessages?.let {
            outState.putBoolean(STATE_ACTION_THREADED, it.threaded)
            it.folderOperation?.let { op -> outState.putString(STATE_FOLDER_OPERATION, op.name) }
            it.folderRequestId?.let { id -> outState.putString(STATE_FOLDER_REQUEST_ID, id) }
            it.deleteUidValidities?.let { epochs -> outState.putLongArray(STATE_DELETE_UID_VALIDITIES, epochs.toLongArray()) }
            it.deleteRowIds?.let { ids -> outState.putLongArray(STATE_DELETE_ROW_IDS, ids.toLongArray()) }
        }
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

        messagingControllerRegistry.addListener(activityListener)

        updateTitle()
    }

    override fun onPause() {
        folderProjections?.ownerLost()
        super.onPause()

        messagingControllerRegistry.removeListener(activityListener)
    }

    private fun goBack() {
        fragmentListener.goBack()
    }

    private val composeAccountId: AccountId?
        get() = if (isSingleAccountMode) account?.id else null

    fun onCompose() {
        fragmentListener.onCompose(composeAccountId)
    }

    private fun changeSort(sortType: SortType) {
        val sortAscending = if (this.sortType == sortType) !sortAscending else null
        changeSort(sortType, sortAscending)
    }

    private fun onRemoteSearchRequested() {
        val folderId = currentFolder!!.databaseId
        val queryString = localSearch.remoteSearchArguments

        isRemoteSearch = true
        swipeRefreshLayout?.isEnabled = false

        val account = this.account ?: return

        remoteSearchFuture = messagingController.searchRemoteMessages(
            account.id,
            folderId,
            queryString,
            null,
            null,
            activityListener,
        )
        legacyViewModel.getMessageListLiveData().value?.let(::updateEmptyState)

        invalidateMenu()
    }

    /**
     * Change the sort type and sort order used for the message list.
     *
     * @param sortType Specifies which field to use for sorting the message list.
     * @param sortAscending Specifies the sort order. If this argument is `null` the default search order for the
     *   sort type is used.
     */
    // FIXME: Don't save the changes in the UI thread
    private fun changeSort(sortType: SortType, sortAscending: Boolean?) {
        this.sortType = sortType
        val account = this.account
        if (account != null) {
            val resolvedAscending = sortAscending ?: (account.sortAscending[sortType] ?: sortType.isDefaultAscending)
            this.sortAscending = resolvedAscending

            val newSortAscendingMap = account.sortAscending.toMutableMap().apply {
                this[sortType] = resolvedAscending
            }

            this.sortDateAscending = newSortAscendingMap[SortType.SORT_DATE] ?: SortType.SORT_DATE.isDefaultAscending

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
            LegacyMail.sortType = this.sortType
            if (sortAscending == null) {
                this.sortAscending = LegacyMail.isSortAscending(this.sortType)
            } else {
                this.sortAscending = sortAscending
            }
            LegacyMail.setSortAscending(this.sortType, this.sortAscending)
            sortDateAscending = LegacyMail.isSortAscending(SortType.SORT_DATE)

            LegacyMail.saveSettingsAsync()
        }

        reSort()
    }

    private fun reSort() {
        val toastString = sortTypeToastProvider.getToast(sortType, sortAscending)
        Toast.makeText(activity, toastString, Toast.LENGTH_SHORT).show()
        loadMessageList()
    }

    fun onCycleSort() {
        val sortTypes = SortType.entries
        val currentIndex = sortTypes.indexOf(sortType)
        val newIndex = if (currentIndex == sortTypes.lastIndex) 0 else currentIndex + 1
        val nextSortType = sortTypes[newIndex]
        changeSort(nextSortType)
    }

    private fun onDelete(items: List<MessageListItem>, count: Int) {
        val pending = PendingMessageAction(
            items.map { it.messageReference }, showingThreadedList, items.map { it.databaseId }, items.map { it.uidValidity },
        )
        if (interactionSettings.isConfirmDelete) {
            activeMessages = pending
            showDialog(R.id.dialog_confirm_delete, count)
        } else {
            stagePendingDelete(pending)
        }
    }

    private fun stagePendingDelete(pending: PendingMessageAction) {
        val ids = pending.deleteRowIds?.takeIf { it.size == pending.messages.size } ?: return
        val epochs = pending.deleteUidValidities?.takeIf { it.size == ids.size } ?: return
        val rows = pending.messages.mapIndexed { index, reference -> UiDeleteRow(reference, ids[index], epochs[index]) }
        onDeleteConfirmed(pending.messages, pending.threaded) { _, threaded ->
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

    private fun onEmptySpam() {
        if (isShowingSpamFolder) {
            showDialog(R.id.dialog_confirm_empty_spam)
        }
    }

    private val isShowingSpamFolder: Boolean
        get() {
            if (!isSingleFolderMode) return false
            return currentFolder!!.databaseId == account!!.spamFolderId
        }

    private fun onEmptyTrash() {
        if (isShowingTrashFolder) {
            showDialog(R.id.dialog_confirm_empty_trash)
        }
    }

    private val isShowingTrashFolder: Boolean
        get() {
            if (!isSingleFolderMode) return false
            return currentFolder!!.databaseId == account!!.trashFolderId
        }

    private fun showDialog(dialogId: Int, selectionCount: Int = 1) {
        val dialogFragment = when (dialogId) {
            R.id.dialog_confirm_spam -> {
                val title = getString(R.string.dialog_confirm_spam_title)
                val message = resources.getQuantityString(
                    R.plurals.dialog_confirm_spam_message,
                    selectionCount,
                    selectionCount,
                )
                val confirmText = getString(R.string.dialog_confirm_spam_confirm_button)
                val cancelText = getString(R.string.dialog_confirm_spam_cancel_button)
                ConfirmationDialogFragment.newInstance(dialogId, title, message, confirmText, cancelText)
            }

            R.id.dialog_confirm_delete -> {
                val title = getString(R.string.dialog_confirm_delete_title)
                val message = resources.getQuantityString(
                    R.plurals.dialog_confirm_delete_messages,
                    selectionCount,
                    selectionCount,
                )
                val confirmText = getString(R.string.dialog_confirm_delete_confirm_button)
                val cancelText = getString(R.string.dialog_confirm_delete_cancel_button)
                ConfirmationDialogFragment.newDestructiveInstance(dialogId, title, message, confirmText, cancelText)
            }

            R.id.dialog_confirm_mark_all_as_read -> {
                val title = getString(R.string.dialog_confirm_mark_all_as_read_title)
                val message = getString(R.string.dialog_confirm_mark_all_as_read_message)
                val confirmText = getString(R.string.dialog_confirm_mark_all_as_read_confirm_button)
                val cancelText = getString(R.string.dialog_confirm_mark_all_as_read_cancel_button)
                ConfirmationDialogFragment.newInstance(dialogId, title, message, confirmText, cancelText)
            }

            R.id.dialog_confirm_empty_spam -> {
                val title = getString(R.string.dialog_confirm_empty_spam_title)
                val message = getString(R.string.dialog_confirm_empty_spam_message)
                val confirmText = getString(R.string.dialog_confirm_delete_confirm_button)
                val cancelText = getString(R.string.dialog_confirm_delete_cancel_button)
                ConfirmationDialogFragment.newDestructiveInstance(dialogId, title, message, confirmText, cancelText)
            }

            R.id.dialog_confirm_empty_trash -> {
                val title = getString(R.string.dialog_confirm_empty_trash_title)
                val message = getString(R.string.dialog_confirm_empty_trash_message)
                val confirmText = getString(R.string.dialog_confirm_delete_confirm_button)
                val cancelText = getString(R.string.dialog_confirm_delete_cancel_button)
                ConfirmationDialogFragment.newDestructiveInstance(dialogId, title, message, confirmText, cancelText)
            }

            else -> {
                throw RuntimeException("Called showDialog(int, int) with unknown dialog id.")
            }
        }

        // These three requests originate only in the list toolbar menu.
        if (dialogId == R.id.dialog_confirm_mark_all_as_read || dialogId == R.id.dialog_confirm_empty_spam ||
            dialogId == R.id.dialog_confirm_empty_trash) {
            dialogFragment.setEntryEdge(app.smallthings.email.core.ui.dialog.NativeSheetEdge.TOP)
        }
        if (dialogId == R.id.dialog_confirm_empty_spam || dialogId == R.id.dialog_confirm_empty_trash) {
            val folder = currentFolder ?: return
            val confirmedAccount = account ?: return
            val accountId = confirmedAccount.id
            dialogFragment.requireArguments().apply {
                putSerializable(ARG_EMPTY_SCOPE, IncomingMailboxScope(confirmedAccount))
                putString(ARG_EMPTY_ACCOUNT, accountId.toString())
                putLong(ARG_EMPTY_FOLDER, folder.databaseId)
                putString(ARG_EMPTY_SERVER_ID, folder.serverId)
            }
        }
        dialogFragment.setTargetFragment(this, dialogId)
        dialogFragment.show(parentFragmentManager, getDialogTag(dialogId))
    }

    private fun getDialogTag(dialogId: Int): String {
        return "dialog-$dialogId"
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

        searchView.setQuery(initialSearchViewQuery, false)
        searchView.isIconified = initialSearchViewIconified

        this.searchView = searchView
    }

    private fun prepareComposeMenu(menu: Menu) {
        menu.findItem(R.id.compose).isVisible = !isShowFloatingActionButton
    }

    private fun prepareMenu(menu: Menu) {
        prepareComposeMenu(menu)
        prepareSortMenu(menu)
        menu.findItem(R.id.select_all).isVisible = true
        menu.findItem(R.id.mark_all_as_read).isVisible = isMarkAllAsReadSupported
        menu.findItem(R.id.empty_spam).isVisible = isShowingSpamFolder
        menu.findItem(R.id.empty_trash).isVisible = isShowingTrashFolder

        if (isSingleAccountMode) {
            menu.findItem(R.id.send_messages).isVisible = isOutbox
            menu.findItem(R.id.expunge).isVisible = isRemoteFolder && shouldShowExpungeAction()
        } else {
            menu.findItem(R.id.send_messages).isVisible = false
            menu.findItem(R.id.expunge).isVisible = false
        }

        menu.findItem(R.id.search_remote).isVisible = !isRemoteSearch && isRemoteSearchAllowed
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
            R.id.compose -> {
                onCompose()
            }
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
            R.id.empty_spam -> onEmptySpam()
            R.id.empty_trash -> onEmptyTrash()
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

    private fun updateFooterText() {
        val currentFolder = this.currentFolder
        val account = this.account

        val footerText = if (initialMessageListLoad) {
            null
        } else if (localSearch.isManualSearch || currentFolder == null || account == null) {
            null
        } else if (currentFolder.loading) {
            getString(R.string.status_loading_more)
        } else if (!currentFolder.moreMessages) {
            null
        } else if (account.displayCount == 0) {
            getString(R.string.message_list_load_more_messages_action)
        } else {
            getString(R.string.load_more_messages_fmt, account.displayCount)
        }

        updateFooterText(footerText)
    }

    fun updateFooterText(text: String?) {
        adapter.updateFooter(text)
    }

    private fun selectAll() {
        if (adapter.itemCount == 0) {
            // Nothing to do if there are no messages
            return
        }

        adapter.selectAll()

        if (actionMode == null) {
            startAndPrepareActionMode()
        }

        computeBatchDirection()
        updateActionMode()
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

        if (actionMode == null) {
            startAndPrepareActionMode()
        }

        computeBatchDirection()
        updateActionMode()
    }

    override fun onToggleMessageSelection(item: MessageListItem) {
        toggleMessageSelect(item)
    }

    override fun onToggleMessageFlag(item: MessageListItem) {
        setFlag(item, Flag.FLAGGED, !item.isStarred)
    }

    private fun updateActionMode() {
        val actionMode = actionMode ?: error("actionMode == null")
        actionMode.title = getString(MessageListApiR.string.actionbar_selected, adapter.selectedCount)
        actionModeCallback.enableSelectAll(!adapter.isAllSelected)

        actionMode.invalidate()
    }

    private fun computeBatchDirection() {
        val selectedMessages = adapter.selectedMessages
        val notAllRead = !selectedMessages.all { it.isRead }
        val notAllStarred = !selectedMessages.all { it.isStarred }

        actionModeCallback.showMarkAsRead(notAllRead)
        actionModeCallback.showFlag(notAllStarred)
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

        computeBatchDirection()
    }

    private fun setFlagForSelected(flag: Flag, newState: Boolean) {
        if (adapter.selected.isEmpty()) return

        val messageMap = mutableMapOf<LegacyAccount, MutableList<Long>>()
        val threadMap = mutableMapOf<LegacyAccount, MutableList<Long>>()
        val accounts = mutableSetOf<LegacyAccount>()

        for (messageListItem in adapter.selectedMessages) {
            val account = messageListItem.account
            accounts.add(account)

            if (showingThreadedList && messageListItem.threadCount > 1) {
                val threadRootIdList = threadMap.getOrPut(account) { mutableListOf() }
                threadRootIdList.add(messageListItem.threadRoot)
            } else {
                val messageIdList = messageMap.getOrPut(account) { mutableListOf() }
                messageIdList.add(messageListItem.databaseId)
            }
        }

        for (account in accounts) {
            messageMap[account]?.let { messageIds ->
                messagingController.setFlag(account.id, messageIds, flag, newState)
            }

            threadMap[account]?.let { threadRootIds ->
                messagingController.setFlagForThreads(account.id, threadRootIds, flag, newState)
            }
        }

        computeBatchDirection()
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
        val owner = messages.commonTransferAccount() ?: return
        if (!checkCopyOrMovePossible(messages, operation)) return

        // Remember the selected messages so they are available in the registerForActivityResult() callbacks
        val requestId = java.util.UUID.randomUUID().toString()
        activeMessages = PendingMessageAction(messages, showingThreadedList, folderOperation = operation, folderRequestId = requestId)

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

    private fun List<MessageReference>.commonTransferAccount(): AccountId? {
        val owner = firstOrNull()?.accountId ?: return null
        return owner.takeIf { all { message -> message.accountId == owner } }
    }

    private fun handleChooseFolderResult(reply: ListFolderChoiceContract.Reply, operation: FolderOperation) {
        val pending = activeMessages ?: return
        if (reply.requestId == null || reply.requestId != pending.folderRequestId || pending.folderOperation != operation) return
        activeMessages = null
        val result = reply.selection ?: return
        if (result.folderId <= 0L) return
        val owner = pending.messages.commonTransferAccount() ?: return
        if (copyOrMove(pending.messages, result.folderId, operation, pending.threaded)) {
            lastSelectedFolderStore.set(owner, result.folderId)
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

    private fun onSpam(messages: List<MessageReference>, count: Int) {
        if (interactionSettings.isConfirmSpam) {
            // remember the message selection for #onCreateDialog(int)
            activeMessages = PendingMessageAction(messages, showingThreadedList)
            showDialog(R.id.dialog_confirm_spam, count)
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
        if (messages.isEmpty()) return false

        val account = accountManager.findById(messages.first().accountId) ?: return false
        if (operation == FolderOperation.MOVE &&
            !messagingController.isMoveCapable(account.id) ||
            operation == FolderOperation.COPY &&
            !messagingController.isCopyCapable(account.id)
        ) {
            return false
        }

        for (message in messages) {
            if (operation == FolderOperation.MOVE &&
                !messagingController.isMoveCapable(message) ||
                operation == FolderOperation.COPY &&
                !messagingController.isCopyCapable(message)
            ) {
                val toast = Toast.makeText(
                    activity,
                    R.string.move_copy_cannot_copy_unsynced_message,
                    Toast.LENGTH_LONG,
                )
                toast.show()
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
    ): Boolean {
        val owner = messages.commonTransferAccount() ?: return false
        if (!checkCopyOrMovePossible(messages, operation)) return false

        val folderMap = messages.asSequence()
            .filterNot { it.folderId == destinationFolderId }
            .groupBy { it.folderId }

        for ((folderId, messagesInFolder) in folderMap) {
            when (operation) {
                FolderOperation.MOVE if threaded -> {
                    messagingController.moveMessagesInThread(
                        owner,
                        folderId,
                        messagesInFolder,
                        destinationFolderId,
                    )
                }

                FolderOperation.MOVE -> {
                    messagingController.moveMessages(
                        owner,
                        folderId,
                        messagesInFolder,
                        destinationFolderId,
                    )
                }

                FolderOperation.COPY if threaded -> {
                    messagingController.copyMessagesInThread(
                        owner,
                        folderId,
                        messagesInFolder,
                        destinationFolderId,
                    )
                }

                FolderOperation.COPY -> {
                    messagingController.copyMessages(
                        owner,
                        folderId,
                        messagesInFolder,
                        destinationFolderId,
                    )
                }
            }
        }
        return folderMap.isNotEmpty()
    }

    private fun onMoveToDraftsFolder(messages: List<MessageReference>) {
        val account = account ?: return
        showOutboxDeliveryActions(messagingController, messages, account.hasDraftsFolder())
        activeMessages = null
    }

    override fun doPositiveClick(dialogId: Int, arguments: Bundle) {
        if (dialogId != R.id.dialog_confirm_empty_spam && dialogId != R.id.dialog_confirm_empty_trash) {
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
        if (dialogId == R.id.dialog_confirm_empty_spam) {
            messagingController.emptySpam(accountId, folder.databaseId, serverId, scope)
        } else {
            messagingController.emptyTrash(accountId, folder.databaseId, serverId, scope)
        }
    }

    override fun doPositiveClick(dialogId: Int) {
        when (dialogId) {
            R.id.dialog_confirm_spam -> {
                val pending = activeMessages ?: return
                onSpamConfirmed(pending.messages, pending.threaded)
                activeMessages = null
            }

            R.id.dialog_confirm_delete -> {
                val pending = activeMessages ?: return
                stagePendingDelete(pending)
                activeMessages = null
                activeMessage = null
                adapter.activeMessage = null
            }

            R.id.dialog_confirm_mark_all_as_read -> {
                markAllAsRead()
            }

        }
    }

    override fun doNegativeClick(dialogId: Int) {
        if (dialogId == R.id.dialog_confirm_spam || dialogId == R.id.dialog_confirm_delete) {
            val activeMessages = this.activeMessages?.messages ?: return
            if (activeMessages.size == 1) {
                // List item might have been swiped and is still showing the "swipe action background"
                resetSwipedView(activeMessages.first())
            }

            this.activeMessages = null
        }
    }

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

    override fun dialogCancelled(dialogId: Int) {
        doNegativeClick(dialogId)
    }

    private fun checkMail() {
        if (homeRefreshInProgress) return
        val surface = swipeRefreshLayout ?: return
        homeRefreshInProgress = true
        folderProjections?.interrupt()
        homeMailSynchronizer.synchronize(
            accountIds = accountIds.toSet(),
            role = localSearch.unifiedFolderRole,
            remoteFolders = remoteFolderTargets,
            listener = activityListener,
        ) { success ->
            surface.post {
                if (surface === swipeRefreshLayout) {
                    homeRefreshInProgress = false
                    surface.isRefreshing = false
                    folderProjections?.schedule()
                    if (!success) {
                        Toast.makeText(surface.context, R.string.message_list_sync_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onStop() {
        clearPressedDocument()
        // If we represent a remote search, then kill that before going back.
        if (isRemoteSearch && remoteSearchFuture != null) {
            try {
                logger.info(logTag) { "Remote search in progress, attempting to abort..." }

                // Canceling the future stops any message fetches in progress.
                val cancelSuccess = remoteSearchFuture!!.cancel(true) // mayInterruptIfRunning = true
                if (!cancelSuccess) {
                    logger.error(logTag) { "Could not cancel remote search future." }
                }

                // Closing the folder will kill off the connection if we're mid-search.
                val searchAccount = account!!

                // Send a remoteSearchFinished() message for good measure.
                activityListener.remoteSearchFinished(
                    currentFolder!!.databaseId,
                    0,
                    searchAccount.remoteSearchNumResults,
                    null,
                )
            } catch (e: Exception) {
                // Since the user is going back, log and squash any exceptions.
                logger.error(logTag, e) { "Could not abort remote search before going back" }
            }
        }

        super.onStop()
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
            return bound.takeIf { adapter.getPosition(it) != null }
        }

    private val selectedMessages: List<MessageReference>
        get() = adapter.selectedMessages.map { it.messageReference }

    private val selectedMessagesCount
        get() = adapter.selectedCount

    fun onDelete() {
        selectedMessageListItem?.let { message ->
            onDelete(listOf(message), selectedMessagesCount)
        }
    }

    fun toggleMessageSelect() {
        selectedMessageListItem?.let { messageListItem ->
            toggleMessageSelect(messageListItem)
        }
    }

    fun onToggleFlagged() {
        selectedMessageListItem?.let { messageListItem ->
            setFlag(messageListItem, Flag.FLAGGED, !messageListItem.isStarred)
        }
    }

    fun onToggleRead() {
        selectedMessageListItem?.let { messageListItem ->
            setFlag(messageListItem, Flag.SEEN, !messageListItem.isRead)
        }
    }

    fun onMove() {
        selectedMessageListItem?.takeUnless { it.isInOutbox }?.let { onMove(it.messageReference) }
    }

    fun onArchive() {
        selectedMessage?.let { message ->
            onArchive(message)
        }
    }

    fun onCopy() {
        selectedMessageListItem?.takeUnless { it.isInOutbox }?.let { onCopy(it.messageReference) }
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
        // Remote search is useless without the network.
        if (hasConnectivity == true) {
            onRemoteSearchRequested()
        } else {
            Toast.makeText(activity, getText(R.string.remote_search_unavailable_no_network), Toast.LENGTH_SHORT).show()
        }
    }

    private val isRemoteSearchAllowed: Boolean
        get() = isManualSearch &&
            !isRemoteSearch &&
            isSingleFolderMode &&
            (account?.id?.let { messagingController.isPushCapable(it) } == true)

    fun onSearchRequested(query: String): Boolean {
        val folderId = currentFolder?.databaseId
        return fragmentListener.startSearch(query, account?.id, folderId)
    }

    private var listUpdate: Job? = null

    private fun setMessageList(messageListInfo: MessageListInfo) {
        // The retained LiveData may replay the previous window's rows before its new query finishes.
        if (messageListInfo === cachedListBeforeSelectionRestore) return
        cachedListBeforeSelectionRestore = null
        listUpdate?.cancel()
        val messageListItems = messageListInfo.messageListItems
        if (isThreadDisplay && messageListItems.isEmpty()) {
            goBack()
            return
        }

        val rows = buildList {
            if (featureFlagProvider.provide(GeneratedFeatureFlagKey.DISPLAY_IN_APP_NOTIFICATIONS).isEnabled()) {
                add(MessageListViewItem.InAppNotificationBannerList)
            }
            messageListItems.forEach { add(MessageListViewItem.Message(it)) }
        }
        listUpdate = viewLifecycleOwner.lifecycleScope.launch {
            if (adapter.submitMessages(rows, threaded = messageListInfo.showingThreadedList)) {
                displayCommittedList(messageListInfo)
            }
        }
    }

    private fun displayCommittedList(messageListInfo: MessageListInfo) {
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
        computeBatchDirection()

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
        val isShowingEmptyState = isEmpty && remoteSearchFuture == null

        val emptyView = emptyView ?: return
        emptyView.isVisible = isShowingEmptyState
        if (!isShowingEmptyState) return

        val emptyState = MessageListEmptyState.of(
            isSearch = isManualSearch,
            hasUnsyncedFolders = messageListInfo.hasUnsyncedFolders,
            isPullToSyncAllowed = isCheckMailAllowed,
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

        if (actionMode == null) {
            startAndPrepareActionMode()
        }

        updateActionMode()
    }

    private fun startAndPrepareActionMode() {
        actionMode = fragmentListener.startSupportActionMode(actionModeCallback)
        actionMode?.invalidate()
    }

    fun finishActionMode() {
        actionMode?.finish()
    }

    fun remoteSearchFinished() {
        if (isRemoteSearch) swipeRefreshLayout?.isRefreshing = false
        remoteSearchFuture = null
        legacyViewModel.getMessageListLiveData().value?.let(::updateEmptyState)
    }

    fun setActiveMessage(messageReference: MessageReference?) {
        activeMessage = messageReference
        if (messageReference == null) folderProjections?.schedule() else folderProjections?.interrupt()

        rememberSortOverride(messageReference)

        // Reload message list with modified query that always includes the active message
        if (isAdded) {
            loadMessageList()
        }

        // Redraw list immediately
        if (::adapter.isInitialized) {
            adapter.activeMessage = activeMessage

            if (messageReference != null) {
                scrollToMessage(messageReference)
            }
        }
    }

    fun onFullyActive() {
        folderProjections?.schedule()
        maybeShowFloatingActionButton()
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

    // For the last N displayed messages we remember the original 'read' and 'starred' state of the messages. We pass
    // this information to MessageListLoader so messages can be sorted according to these remembered values and not the
    // current state. This way messages, that are marked as read/unread or starred/not starred while being displayed,
    // won't immediately change position in the message list if the list is sorted by these fields.
    // The main benefit is that the swipe to next/previous message feature will work in a less surprising way.
    private fun rememberSortOverride(messageReference: MessageReference?) {
        val messageSortOverrides = legacyViewModel.messageSortOverrides

        if (messageReference == null) {
            messageSortOverrides.clear()
            return
        }

        if (sortType != SortType.SORT_UNREAD && sortType != SortType.SORT_FLAGGED) return

        val messageListItem = adapter.getItem(messageReference) ?: return

        val existingEntry = messageSortOverrides.firstOrNull { it.first == messageReference }
        if (existingEntry != null) {
            messageSortOverrides.remove(existingEntry)
            messageSortOverrides.addLast(existingEntry)
        } else {
            messageSortOverrides.addLast(
                messageReference to MessageSortOverride(messageListItem.isRead, messageListItem.isStarred),
            )
            if (messageSortOverrides.size > MAXIMUM_MESSAGE_SORT_OVERRIDES) {
                messageSortOverrides.removeFirst()
            }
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
            showDialog(R.id.dialog_confirm_mark_all_as_read)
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

    private val isCheckMailSupported: Boolean
        get() = allAccounts || !isSingleAccountMode || !isSingleFolderMode || isRemoteFolder

    private val isCheckMailAllowed: Boolean
        get() = !isManualSearch && accountIds.isNotEmpty() && isCheckMailSupported && hasRemoteFolders

    private val isPullToRefreshAllowed: Boolean
        get() = isRemoteSearchAllowed || isCheckMailAllowed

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
            when (action) {
                SwipeAction.None -> Unit
                SwipeAction.ToggleSelection -> {
                    toggleMessageSelect(item)
                }

                SwipeAction.ToggleRead -> {
                    setFlag(item, Flag.SEEN, !item.isRead)
                }

                SwipeAction.ToggleStar -> {
                    setFlag(item, Flag.FLAGGED, !item.isStarred)
                }

                SwipeAction.ArchiveDisabled ->
                    NativeNotice
                        .make(
                            requireNotNull(view),
                            R.string.archiving_not_available_for_this_account,
                            NativeNotice.LENGTH_LONG,
                        )
                        .show()

                SwipeAction.ArchiveSetupArchiveFolder -> setupArchiveFolderDialogFragmentFactory.show(
                    accountUuid = item.account.id.toString(),
                    fragmentManager = parentFragmentManager,
                )

                SwipeAction.Archive -> {
                    onArchive(item.messageReference)
                }

                SwipeAction.Delete -> {
                    onDelete(listOf(item), item.threadCount)
                }

                SwipeAction.Spam -> {
                    onSpam(listOf(item.messageReference), item.threadCount)
                }

                SwipeAction.Move -> {
                    val messageReference = item.messageReference
                    resetSwipedView(messageReference)
                    onMove(messageReference)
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
        when (action) {
            SwipeAction.None -> false
            SwipeAction.ToggleSelection -> true
            SwipeAction.ToggleRead -> !isOutbox
            SwipeAction.ToggleStar -> !isOutbox
            SwipeAction.Archive, SwipeAction.ArchiveDisabled, SwipeAction.ArchiveSetupArchiveFolder -> {
                !isOutbox && item.folderId != item.account.archiveFolderId
            }

            SwipeAction.Delete -> true
            SwipeAction.Move -> !isOutbox && !item.isInOutbox && messagingController.isMoveCapable(item.account.id)
            SwipeAction.Spam -> !isOutbox && item.account.hasSpamFolder() && item.folderId != item.account.spamFolderId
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

    internal inner class MessageListActivityListener : SimpleMessagingListener() {
        private val lock = Any()

        @GuardedBy("lock")
        private var folderCompleted = 0

        @GuardedBy("lock")
        private var folderTotal = 0

        override fun remoteSearchFailed(folderServerId: String?, err: String?) {
            handler.post {
                activity?.let { activity ->
                    Toast.makeText(activity, R.string.remote_search_error, Toast.LENGTH_LONG).show()
                }
            }
        }

        override fun remoteSearchStarted(folderId: Long) {
            handler.progress(true)
            handler.updateFooter(getString(R.string.remote_search_sending_query))
        }

        override fun enableProgressIndicator(enable: Boolean) {
            handler.progress(enable)
        }

        override fun remoteSearchFinished(
            folderId: Long,
            numResults: Int,
            maxResults: Int,
            extraResults: List<String>?,
        ) {
            handler.progress(false)
            handler.remoteSearchFinished()

            extraSearchResults = extraResults
            if (extraResults != null && extraResults.isNotEmpty()) {
                handler.updateFooter(String.format(getString(R.string.load_more_messages_fmt), maxResults))
            } else {
                handler.updateFooter(null)
            }
        }

        override fun remoteSearchServerQueryComplete(folderId: Long, numResults: Int, maxResults: Int) {
            handler.progress(true)

            val footerText = if (maxResults != 0 && numResults > maxResults) {
                resources.getQuantityString(
                    R.plurals.remote_search_downloading_limited,
                    maxResults,
                    maxResults,
                    numResults,
                )
            } else {
                resources.getQuantityString(R.plurals.remote_search_downloading, numResults, numResults)
            }

            handler.updateFooter(footerText)
            informUserOfStatus()
        }

        private fun informUserOfStatus() {
            handler.refreshTitle()
        }

        override fun synchronizeMailboxStarted(accountId: AccountId, folderId: Long) {
            if (updateForMe(accountId, folderId)) {
                handler.progress(true)
                handler.folderLoading(folderId, true)

                synchronized(lock) {
                    folderCompleted = 0
                    folderTotal = 0
                }

                informUserOfStatus()
            }
        }

        override fun synchronizeMailboxHeadersProgress(
            accountId: AccountId,
            folderServerId: String,
            completed: Int,
            total: Int,
        ) {
            synchronized(lock) {
                folderCompleted = completed
                folderTotal = total
            }

            informUserOfStatus()
        }

        override fun synchronizeMailboxHeadersFinished(
            accountId: AccountId,
            folderServerId: String,
            total: Int,
            completed: Int,
        ) {
            synchronized(lock) {
                folderCompleted = 0
                folderTotal = 0
            }

            informUserOfStatus()
        }

        override fun synchronizeMailboxProgress(accountId: AccountId, folderId: Long, completed: Int, total: Int) {
            synchronized(lock) {
                folderCompleted = completed
                folderTotal = total
            }

            informUserOfStatus()
        }

        override fun synchronizeMailboxFinished(accountId: AccountId, folderId: Long) {
            if (updateForMe(accountId, folderId)) {
                handler.progress(false)
                handler.folderLoading(folderId, false)
            }
        }

        override fun synchronizeMailboxFailed(accountId: AccountId, folderId: Long, message: String) {
            if (updateForMe(accountId, folderId)) {
                handler.progress(false)
                handler.folderLoading(folderId, false)
            }
        }

        override fun checkMailFinished(context: Context?, accountId: AccountId?) {
            handler.progress(false)
        }

        private fun updateForMe(accountId: AccountId?, folderId: Long): Boolean {
            if (accountId == null || accountId !in accountIds) return false

            val folderIds = localSearch.folderIds
            return folderIds.isEmpty() || folderId in folderIds
        }

        fun getFolderCompleted(): Int {
            synchronized(lock) {
                return folderCompleted
            }
        }

        fun getFolderTotal(): Int {
            synchronized(lock) {
                return folderTotal
            }
        }
    }

    internal inner class ActionModeCallback : ActionMode.Callback {
        private var selectAll: MenuItem? = null
        private var markAsRead: MenuItem? = null
        private var markAsUnread: MenuItem? = null
        private var flag: MenuItem? = null
        private var unflag: MenuItem? = null
        private var disableMarkAsRead = false
        private var disableFlag = false

        private fun readableSelection() = adapter.selectedMessages.singleOrNull()?.takeUnless {
            isOutbox || it.folderId == it.account.draftsFolderId || showingThreadedList && it.threadCount > 1
        }?.messageReference

        private fun transferSelection(): List<MessageReference>? {
            val rows = adapter.selectedMessages
            if (isOutbox || rows.any { it.isInOutbox }) return null
            return rows.map { it.messageReference }.takeIf { it.commonTransferAccount() != null }
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.findItem(R.id.open_as_plain_text).isVisible = readableSelection() != null
            selectAll = menu.findItem(R.id.select_all)
            markAsRead = menu.findItem(R.id.mark_as_read)
            markAsUnread = menu.findItem(R.id.mark_as_unread)
            flag = menu.findItem(R.id.flag)
            unflag = menu.findItem(R.id.unflag)

            // we don't support cross account actions atm
            if (!isSingleAccountMode) {
                val accounts = accountUuidsForSelected.mapNotNull { accountUuid ->
                    accountManager.findById(AccountIdFactory.of(accountUuid))
                }

                // Disable archive/spam options here and maybe enable below when checking account capabilities
                menu.findItem(R.id.archive).isVisible = false
                menu.findItem(R.id.spam).isVisible = false

                for (account in accounts) {
                    setContextCapabilities(account, menu)
                }
            }

            val transferOwner = transferSelection()?.first()?.accountId?.let(accountManager::findById)
            menu.findItem(R.id.move).isVisible = transferOwner?.let { messagingController.isMoveCapable(it.id) } == true
            menu.findItem(R.id.copy).isVisible = transferOwner?.let { messagingController.isCopyCapable(it.id) } == true

            return true
        }

        private val accountUuidsForSelected: Set<String>
            get() = adapter.selectedMessages.mapToSet { it.account.id.toString() }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            selectAll = null
            markAsRead = null
            markAsUnread = null
            flag = null
            unflag = null

            adapter.clearSelected()
        }

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.message_list_context_menu, menu)

            setContextCapabilities(account, menu)
            return true
        }

        private fun setContextCapabilities(account: LegacyAccount?, menu: Menu) {
            if (!isSingleAccountMode || account == null) {
                // We don't support cross-account copy/move operations right now
                menu.findItem(R.id.move).isVisible = false
                menu.findItem(R.id.copy).isVisible = false

                if (account?.hasArchiveFolder() == true) {
                    menu.findItem(R.id.archive).isVisible = true
                }

                if (account?.hasSpamFolder() == true) {
                    menu.findItem(R.id.spam).isVisible = true
                }
            } else if (isOutbox) {
                menu.findItem(R.id.mark_as_read).isVisible = false
                menu.findItem(R.id.mark_as_unread).isVisible = false
                menu.findItem(R.id.archive).isVisible = false
                menu.findItem(R.id.copy).isVisible = false
                menu.findItem(R.id.flag).isVisible = false
                menu.findItem(R.id.unflag).isVisible = false
                menu.findItem(R.id.spam).isVisible = false
                menu.findItem(R.id.move).isVisible = false

                disableMarkAsRead = true
                disableFlag = true

                menu.findItem(R.id.move_to_drafts).apply {
                    isVisible = true
                    setTitle(R.string.outbox_delivery_title)
                }
            } else {
                if (!messagingController.isCopyCapable(account.id)) {
                    menu.findItem(R.id.copy).isVisible = false
                }

                if (!messagingController.isMoveCapable(account.id)) {
                    menu.findItem(R.id.move).isVisible = false
                    menu.findItem(R.id.archive).isVisible = false
                    menu.findItem(R.id.spam).isVisible = false
                } else {
                    if (!account.hasArchiveFolder() || isArchiveFolder) {
                        menu.findItem(R.id.archive).isVisible = false
                    }

                    if (!account.hasSpamFolder() || isSpamFolder) {
                        menu.findItem(R.id.spam).isVisible = false
                    }
                }
            }
        }

        fun enableSelectAll(enabled: Boolean) {
            selectAll?.isEnabled = enabled
        }

        fun showMarkAsRead(show: Boolean) {
            if (!disableMarkAsRead) {
                markAsRead?.isVisible = show
                markAsUnread?.isVisible = !show
            }
        }

        fun showFlag(show: Boolean) {
            if (!disableFlag) {
                flag?.isVisible = show
                unflag?.isVisible = !show
            }
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            // In the following we assume that we can't move or copy mails to the same folder. Also that spam isn't
            // available if we are in the spam folder, same for archive.

            val endSelectionMode = when (item.itemId) {
                R.id.open_as_plain_text -> {
                    val target = readableSelection() ?: return false
                    clearPressedDocument()
                    mode.finish()
                    fragmentListener.openMessageAsPlainText(target)
                    return true
                }

                R.id.delete -> {
                    onDelete(adapter.selectedMessages, selectedMessagesCount)
                    true
                }

                R.id.mark_as_read -> {
                    setFlagForSelected(Flag.SEEN, true)
                    false
                }

                R.id.mark_as_unread -> {
                    setFlagForSelected(Flag.SEEN, false)
                    false
                }

                R.id.flag -> {
                    setFlagForSelected(Flag.FLAGGED, true)
                    false
                }

                R.id.unflag -> {
                    setFlagForSelected(Flag.FLAGGED, false)
                    false
                }

                R.id.select_all -> {
                    selectAll()
                    false
                }

                R.id.archive -> {
                    onArchive(selectedMessages)
                    // TODO: Only finish action mode if all messages have been moved.
                    true
                }

                R.id.spam -> {
                    onSpam(selectedMessages, selectedMessagesCount)
                    // TODO: Only finish action mode if all messages have been moved.
                    true
                }

                R.id.move -> {
                    onMove(transferSelection() ?: return false)
                    true
                }

                R.id.move_to_drafts -> {
                    onMoveToDraftsFolder(selectedMessages)
                    true
                }

                R.id.copy -> {
                    onCopy(transferSelection() ?: return false)
                    true
                }

                else -> return false
            }

            if (endSelectionMode) {
                mode.finish()
            }

            return true
        }
    }

    private enum class FolderOperation {
        COPY,
        MOVE,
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
        private const val STATE_ACTIVE_MESSAGES = "activeMessages"
        private const val STATE_FOLDER_OPERATION = "activeFolderOperation"
        private const val STATE_FOLDER_REQUEST_ID = "activeFolderRequestId"
        private const val STATE_DELETE_UID_VALIDITIES = "deleteUidValidities"
        private const val STATE_DELETE_ROW_IDS = "deleteRowIds"
        private const val STATE_ACTION_THREADED = "activeMessagesThreaded"
        private const val STATE_ACTIVE_MESSAGE = "activeMessage"
        private const val STATE_REMOTE_SEARCH_PERFORMED = "remoteSearchPerformed"
        private const val STATE_SEARCH_VIEW_QUERY = "searchViewQuery"
        private const val STATE_SEARCH_VIEW_ICONIFIED = "searchViewIconified"
    }
}
