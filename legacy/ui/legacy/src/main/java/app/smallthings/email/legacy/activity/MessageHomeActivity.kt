package app.smallthings.email.legacy.activity

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ViewAnimator
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.ActionBar
import androidx.appcompat.view.ActionMode
import androidx.core.view.isGone
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.drawerlayout.widget.DrawerLayout.DrawerListener
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.observeReaderWebViewProvider
import app.smallthings.email.core.android.common.view.prepareReaderWebViewBackgroundTasks
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.legacy.ui.base.extensions.withRouteMotion
import app.smallthings.email.compat.core.android.common.compat.BundleCompat
import app.smallthings.email.compat.core.android.common.contact.CachingRepository
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.compat.core.ui.nativeui.common.window.FoldableState
import app.smallthings.email.compat.core.ui.nativeui.common.window.FoldableStateObserver
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.compose.MessageActions
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.search.isUnified
import app.smallthings.email.legacy.search.unifiedFolderRole
import app.smallthings.email.legacy.ui.BuildConfig
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract.MessageListFragmentListener
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.ui.messageview.ReaderPagerQaTiming
import app.smallthings.email.legacy.ui.messageview.ReaderPressPreparationQa
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPool
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment.MessageViewContainerListener
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment.MessageViewFragmentListener
import app.smallthings.email.legacy.ui.messageview.PlaceholderFragment
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.SplitViewMode
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer
import app.smallthings.email.feature.navigation.drawer.dropdown.DropDownDrawer
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.LocalMessageSearchType
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.legacy.serialization.LocalMessageSearchSerializer
import app.smallthings.email.legacy.logging.Log
import org.koin.android.ext.android.inject
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.parameter.parametersOf
import androidx.core.net.toUri
import java.lang.ref.WeakReference
import app.smallthings.email.feature.account.UnifiedAccountId

private const val TAG = "MainActivity"

/**
 * The primary user interface of the application, responsible for displaying and managing the main screen.
 *
 * This Activity serves as the central hub for navigation and content display. It is launched when the
 * application is started from the launcher icon and also handles deep links, such as when a user taps on a
 * "View Message" notification.
 *
 * `MainActivity` manages the overall layout, including the navigation drawer and the main content area,
 * which currently displays either a [MessageListFragmentBridgeContract] or a [MessageViewContainerFragment].
 * It orchestrates the interactions between these fragments and handles the back stack. The responsibilities for
 * managing the action bar, search functionality, and single-pane/split-view layout logic are currently handled
 * here but are intended to be refactored into more dedicated components over time.
 */
@Suppress("TooManyFunctions", "LargeClass")
open class MessageHomeActivity :
    BaseActivity(),
    MessageListFragmentListener,
    MessageViewFragmentListener,
    MessageViewContainerListener,
    FragmentManager.OnBackStackChangedListener,
    ReaderWebViewPool.Owner {

    private val accountManager: LegacyAccountManager by inject()
    private val defaultFolderProvider: DefaultFolderProvider by inject()
    private val generalSettingsManager: GeneralSettingsManager by inject()
    private val messagingController: MessagingController by inject()
    private val contactRepository: ContactRepository by inject()
    private val coreResourceProvider: CoreResourceProvider by inject()
    private val logger: Logger by inject()
    private val getDefaultAccountId: GetDefaultAccountId by inject()

    private val foldableStateObserver: FoldableStateObserver by inject { parametersOf(this) }

    private lateinit var actionBar: ActionBar

    private var navigationDrawer: NavigationDrawer? = null
    private var openFolderTransaction: FragmentTransaction? = null
    private var progressBar: ProgressBar? = null
    private var messageViewPlaceHolder: PlaceholderFragment? = null
    private val messageListFragmentFactory: MessageListFragmentBridgeContract.Factory by inject()
    private var messageListFragment: MessageListFragmentBridgeContract? = null
    private var messageViewContainerFragment: MessageViewContainerFragment? = null
    private var account: LegacyAccount? = null
    private var search: LocalMessageSearch? = null
    private var singleFolderMode = false

    private var messageListActivityConfig: MessageListActivityConfig? = null

    /**
     * `true` if the message list should be displayed as flat list (i.e. no threading)
     * regardless whether or not message threading was enabled in the settings. This is used for
     * filtered views, e.g. when only displaying the unread messages in a folder.
     */
    private var noThreading = false
    private var displayMode: DisplayMode = DisplayMode.MESSAGE_LIST
    private var messageReference: MessageReference? = null

    /**
     * If this is `true`, only the message view will be displayed and pressing the back button will finish the Activity.
     */
    private var messageViewOnly = false
    private var messageListWasDisplayed = false
    private var viewSwitcher: ViewAnimator? = null
    private val routeMotion = NativeRouteMotion()
    private enum class ReaderWarmup { PROVIDER, WAITING, FAILED, SPARE, DONE, TRIMMED }
    private enum class SwipeSpareReadiness { RETIRE, WAIT_FOR_DRAW, READY }
    private var readerWarmup = ReaderWarmup.PROVIDER
    private var cancelProviderListener: (() -> Unit)? = null
    private var warmupResumed = false
    private var touchingWindow = false
    private var drawerMotionState = DrawerLayout.STATE_IDLE
    private var warmupObserver: ViewTreeObserver? = null
    private var swipeSpareOwner: MessageViewContainerFragment? = null
    private var previewInputOwner: WeakReference<MessageViewContainerFragment>? = null
    private var spentSwipeOpportunity: WeakReference<MessageViewContainerFragment>? = null
    private val swipeScrollChanged = ViewTreeObserver.OnScrollChangedListener {
        val scroll = swipeSpareOwner?.readerSwipeScroll
        if (scroll != null && (scroll.scrollX != 0 || scroll.scrollY != 0)) retireSwipeOpportunity()
    }
    private var drawnWarmupList: RecyclerView? = null
    private var warmupAnimator: RecyclerView.ItemAnimator? = null
    private var animationWakeupOwner: WeakReference<MessageHomeActivity>? = null
    private var warmupIdleQueued = false
    private val providerReadyWakeup = Runnable { observeReaderWarmup() }
    private val warmupScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_IDLE) queueReaderWarmupIfIdle()
        }
    }
    private val warmupPreDraw = ViewTreeObserver.OnPreDrawListener {
        val list = if (swipeSpareOwner == null) currentWarmupList() else null
        if (list !== drawnWarmupList) {
            clearItemAnimationWakeup()
            drawnWarmupList?.removeOnScrollListener(warmupScrollListener)
            drawnWarmupList = list
            if (list != null && readerWarmup == ReaderWarmup.PROVIDER) {
                ReaderOpenQaTrace.contextTrace()?.let { trace ->
                    trace.mark("provider-list-predraw")
                    if (android.os.Build.VERSION.SDK_INT >= 29 && list.isHardwareAccelerated) {
                        list.viewTreeObserver.registerFrameCommitCallback { trace.mark("provider-list-frame-committed") }
                    }
                }
            }
            list?.addOnScrollListener(warmupScrollListener)
        }
        queueReaderWarmupIfIdle()
        true
    }
    private val warmupIdle = MessageQueue.IdleHandler {
        warmupIdleQueued = false
        val owner = swipeSpareOwner
        if (owner != null) {
            when (swipeSpareReadiness(owner)) {
                SwipeSpareReadiness.RETIRE -> stopObservingReaderWarmup()
                SwipeSpareReadiness.WAIT_FOR_DRAW -> Unit
                SwipeSpareReadiness.READY -> {
                    retireSwipeOpportunity()
                    ownedReaderPool?.warmForSwipe()
                    owner.requestIdleNextPreview()
                }
            }
        } else if (canWarmReader()) {
            if (readerWarmup == ReaderWarmup.PROVIDER) ReaderOpenQaTrace.markContext("provider-idle-admitted")
            runReaderWarmup()
        } else if (readerWarmup == ReaderWarmup.PROVIDER) {
            ReaderOpenQaTrace.markContext("provider-idle-rejected")
        }
        false
    }
    private var ownedReaderPool: ReaderWebViewPool? = null
    override val readerWebViewPool: ReaderWebViewPool
        get() = ownedReaderPool ?: ReaderWebViewPool(this).also { ownedReaderPool = it }
    private val nativeSelectionModes by lazy {
        NativeMailActionMode.Controller(this) { findViewById(R.id.toolbar) }
    }

    private val isShowAccountIndicator: Boolean
        get() = messageListFragment?.isShowAccountIndicator ?: true

    @Suppress("ReturnCount")
    public override fun onCreate(savedInstanceState: Bundle?) {
        prepareReaderWebViewBackgroundTasks(applicationContext)
        super.onCreate(savedInstanceState)

        if (useSplitView()) {
            setLayout(R.layout.split_message_list)
        } else {
            setLayout(R.layout.message_list)
            viewSwitcher = findViewById(R.id.container)
        }

        bindNativeHomeHostPalette()
        initializeActionBar()
        initializeDrawer()

        if (!decodeExtras(intent)) {
            return
        }

        if (isDrawerEnabled) {
            configureDrawer()
        }

        findFragments()
        initializeDisplayMode(savedInstanceState)
        initializeLayout()
        supportFragmentManager.addOnBackStackChangedListener(this)
        initializeFragments()
        displayViews()
        initializeFoldableObserver()

        val backPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                this@MessageHomeActivity.handleOnBackPressed(this)
            }
        }
        onBackPressedDispatcher.addCallback(this, backPressedCallback)
    }

    private fun initializeFoldableObserver() {
        // Register lifecycle observer
        lifecycle.addObserver(foldableStateObserver)

        // Observe foldable state changes only when using WHEN_UNFOLDED mode
        lifecycleScope.launch {
            foldableStateObserver.foldableState
                .collect { foldableState ->
                    if (generalSettingsManager.getConfig().display.coreSettings.splitViewMode ==
                        SplitViewMode.WHEN_UNFOLDED
                    ) {
                        handleFoldableStateChange(foldableState)
                    }
                }
        }
    }

    private fun handleFoldableStateChange(foldableState: FoldableState) {
        logger.debug(TAG) { "Handling foldable state change: $foldableState" }

        val shouldUseSplitView = foldableState == FoldableState.UNFOLDED
        val isCurrentlySplitView = displayMode == DisplayMode.SPLIT_VIEW

        if (shouldUseSplitView && !isCurrentlySplitView) {
            // Switch to split view
            logger.debug(TAG) { "Switching to split view due to unfold" }
            recreateWithSplitView()
        } else if (!shouldUseSplitView && isCurrentlySplitView) {
            // Switch to single pane view
            logger.debug(TAG) { "Switching to single pane view due to fold" }
            recreateWithSinglePane()
        }
    }

    private fun recreateWithSplitView() {
        // Recreate activity to properly initialize split view layout
        recreate()
    }

    private fun recreateWithSinglePane() {
        // Recreate activity to properly initialize single pane layout
        recreate()
    }



    @Suppress("ReturnCount")
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        if (isFinishing) {
            return
        }

        setIntent(intent)

        // Start with a fresh fragment back stack
        supportFragmentManager.popBackStackImmediate(
            FIRST_FRAGMENT_TRANSACTION,
            FragmentManager.POP_BACK_STACK_INCLUSIVE,
        )

        removeMessageListFragment()
        removeMessageViewContainerFragment()

        messageReference = null
        search = null

        if (!decodeExtras(intent)) {
            return
        }

        if (isDrawerEnabled) {
            configureDrawer()
        }

        initializeDisplayMode(null)
        initializeFragments()
        displayViews()
    }

    private fun findFragments() {
        val fragmentManager = supportFragmentManager
        messageListFragment = fragmentManager.findFragmentById(
            R.id.message_list_container,
        ) as? MessageListFragmentBridgeContract
        messageViewContainerFragment =
            fragmentManager.findFragmentByTag(FRAGMENT_TAG_MESSAGE_VIEW_CONTAINER) as? MessageViewContainerFragment

        messageListFragment?.let { messageListFragment ->
            messageViewContainerFragment?.setViewModel(messageListFragment.legacyViewModel)
            initializeFromLocalSearch(messageListFragment.localSearch)
        }
    }

    private fun initializeFragments() {
        val fragmentManager = supportFragmentManager

        val hasMessageListFragment = messageListFragment != null
        if (!hasMessageListFragment) {
            val fragmentTransaction = fragmentManager.beginTransaction()
            val messageListFragment = messageListFragmentFactory.newInstance(
                search = search!!,
                isThreadDisplay = false,
                threadedList = generalSettingsManager.getConfig()
                    .display
                    .inboxSettings
                    .isThreadedViewEnabled,
                allowThreading = !noThreading,
            )
            fragmentTransaction.add(R.id.message_list_container, messageListFragment as Fragment)
            fragmentTransaction.commitNow()

            this.messageListFragment = messageListFragment
        }

        // Check if the fragment wasn't restarted and has a MessageReference in the arguments.
        // If so, open the referenced message.
        if (!hasMessageListFragment && messageViewContainerFragment == null && messageReference != null) {
            openMessage(messageReference!!)
        }
    }

    /**
     * Set the initial display mode (message list, message view, or split view).
     *
     * **Note:**
     * This method has to be called after [.findFragments] because the result depends on
     * the availability of a [app.smallthings.email.legacy.ui.messageview.MessageViewFragment] instance.
     */
    private fun initializeDisplayMode(savedInstanceState: Bundle?) {
        if (useSplitView()) {
            displayMode = DisplayMode.SPLIT_VIEW
            return
        }

        val savedDisplayMode = savedInstanceState?.let {
            BundleCompat.getSerializable(it, STATE_DISPLAY_MODE, DisplayMode::class.java)
        }

        displayMode = resolveDisplayMode(
            savedMode = savedDisplayMode,
            isRestoring = savedInstanceState != null,
            hasMessageView = messageViewContainerFragment != null,
            hasMessageReference = messageReference != null,
        )
    }

    private fun useSplitView(): Boolean {
        val splitViewMode = generalSettingsManager.getConfig().display.coreSettings.splitViewMode
        val orientation = resources.configuration.orientation
        return when (splitViewMode) {
            SplitViewMode.ALWAYS -> true
            SplitViewMode.NEVER -> false
            SplitViewMode.WHEN_IN_LANDSCAPE -> orientation == Configuration.ORIENTATION_LANDSCAPE
            SplitViewMode.WHEN_UNFOLDED -> foldableStateObserver.currentState == FoldableState.UNFOLDED
        }
    }

    private fun initializeLayout() {
        progressBar = findViewById(R.id.message_list_progress)
        messageViewPlaceHolder = PlaceholderFragment()
    }

    private fun displayViews() {
        when (displayMode) {
            DisplayMode.MESSAGE_LIST -> {
                showMessageList()
            }

            DisplayMode.MESSAGE_VIEW -> {
                showMessageView()
            }

            DisplayMode.SPLIT_VIEW -> {
                val messageListFragment = checkNotNull(this.messageListFragment)

                messageListWasDisplayed = true
                messageListFragment.setFullyActive()

                messageViewContainerFragment.let { messageViewContainerFragment ->
                    if (messageViewContainerFragment == null) {
                        showMessageViewPlaceHolder()
                    } else {
                        messageViewContainerFragment.isActive = true
                    }
                }

                setDrawerLockState()
                onMessageListDisplayed()
            }
        }
    }

    private fun decodeExtras(intent: Intent): Boolean {
        if (intent.action === Intent.ACTION_SEARCH &&
            !intent.component?.className.equals(
                MessageSearchActivity::class.java.name,
            )
        ) {
            finish()
        }

        val launchData = decodeExtrasToLaunchData(intent)
        // If Unified Folders was disabled show default account instead
        val search = if (launchData.search.isUnified &&
            !generalSettingsManager.getConfig().display.inboxSettings.isShowUnifiedInbox
        ) {
            createDefaultLocalSearch()
        } else {
            launchData.search
        }

        // If no account has been specified, keep the currently active account when opening the Unified Folders
        val account = launchData.account
            ?: account?.takeIf { launchData.search.isUnified }
            ?: search.firstAccount()

        if (account == null) {
            finish()
            return false
        }

        this.account = account
        this.search = search
        singleFolderMode = search.folderIds.size == 1
        noThreading = launchData.noThreading
        messageReference = launchData.messageReference
        messageViewOnly = launchData.messageViewOnly

        return true
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount")
    private fun decodeExtrasToLaunchData(intent: Intent): LaunchData {
        val action = intent.action
        val queryString = intent.getStringExtra(SearchManager.QUERY)

        if (action == ACTION_SHORTCUT) {
            // Handle shortcut intents
            val accountIdRaw = intent.getStringExtra(EXTRA_ACCOUNT)
            if (accountIdRaw != null) {
                val accountId = runCatching { AccountIdFactory.of(accountIdRaw) }.getOrNull()
                    ?: return LaunchData(createDefaultLocalSearch())
                if (accountId == UnifiedAccountId) {
                    return if (intent.getStringExtra(EXTRA_FOLDER_TYPE) == FolderType.INBOX.name) {
                        LaunchData(search = createSearchAccount().relatedSearch)
                    } else {
                        LaunchData(createDefaultLocalSearch())
                    }
                }
                val account = accountManager.findById(accountId)
                if (account == null) {
                    Log.d(TAG, "Account %s not found.", accountId)
                    return LaunchData(createDefaultLocalSearch())
                }

                val folderId = defaultFolderProvider.getDefaultFolder(accountId)
                val search = LocalMessageSearch().apply {
                    addAccountId(accountId)
                    addAllowedFolder(folderId)
                }

                return LaunchData(search = search)
            }
        } else if (action == Intent.ACTION_SEARCH && queryString != null) {
            // Query was received from Search Dialog
            val query = queryString.trim()

            val search = LocalMessageSearch().apply {
                isManualSearch = true
                or(
                    SearchCondition(
                        MessageSearchField.SENDER,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
                or(
                    SearchCondition(
                        MessageSearchField.TO,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
                or(
                    SearchCondition(
                        MessageSearchField.CC,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
                or(
                    SearchCondition(
                        MessageSearchField.BCC,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
                or(
                    SearchCondition(
                        MessageSearchField.SUBJECT,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
                or(
                    SearchCondition(
                        MessageSearchField.MESSAGE_CONTENTS,
                        SearchAttribute.CONTAINS,
                        query,
                    ),
                )
            }

            val appData = intent.getBundleExtra(SearchManager.APP_DATA)
            if (appData != null) {
                val searchAccountIdRaw = appData.getString(EXTRA_SEARCH_ACCOUNT)
                if (searchAccountIdRaw != null) {
                    search.addAccountId(AccountIdFactory.of(searchAccountIdRaw))
                    // searches started from a folder list activity will provide an account, but no folder
                    if (appData.containsKey(EXTRA_SEARCH_FOLDER)) {
                        val folderId = appData.getLong(EXTRA_SEARCH_FOLDER)
                        search.addAllowedFolder(folderId)
                    }
                } else if (BuildConfig.DEBUG) {
                    throw AssertionError("Invalid app data in search intent")
                }
            }

            return LaunchData(
                search = search,
                noThreading = true,
            )
        } else if (intent.hasExtra(EXTRA_MESSAGE_REFERENCE)) {
            val messageReferenceString = intent.getStringExtra(EXTRA_MESSAGE_REFERENCE)
            val messageReference = MessageReference.parse(messageReferenceString)

            if (messageReference != null) {
                val search = if (intent.hasByteArrayExtra(EXTRA_SEARCH)) {
                    intent.getByteArrayExtra(EXTRA_SEARCH)?.let {
                        LocalMessageSearchSerializer.deserialize(it)
                    } ?: messageReference.toLocalSearch()
                } else {
                    messageReference.toLocalSearch()
                }

                return LaunchData(
                    search = search,
                    messageReference = messageReference,
                    messageViewOnly = intent.getBooleanExtra(EXTRA_MESSAGE_VIEW_ONLY, false),
                )
            }
        } else if (intent.hasByteArrayExtra(EXTRA_SEARCH)) {
            // regular LocalSearch object was passed
            val search = intent.getByteArrayExtra(EXTRA_SEARCH)?.let {
                LocalMessageSearchSerializer.deserialize(it)
            }
            val noThreading = intent.getBooleanExtra(EXTRA_NO_THREADING, false)
            val account = intent.getStringExtra(EXTRA_ACCOUNT)?.let { accountUuid ->
                accountManager.findById(AccountIdFactory.of(accountUuid))
            }

            return if (search == null) {
                Log.e(TAG, "No search data found in intent extras.")
                LaunchData(createDefaultLocalSearch())
            } else {
                LaunchData(search = search, account = account, noThreading = noThreading)
            }
        }

        // Default action
        val search = if (generalSettingsManager.getConfig().display.inboxSettings.isShowUnifiedInbox) {
            createSearchAccount().relatedSearch
        } else {
            createDefaultLocalSearch()
        }

        return LaunchData(search)
    }

    private fun createDefaultLocalSearch(accountId: AccountId? = null): LocalMessageSearch {
        val account = accountId?.let { accountManager.findById(it) } ?: run {
            val defaultAccountId = getDefaultAccountId() ?: error("No default account available")
            accountManager.findById(defaultAccountId) ?: error("Default account not found")
        }
        return LocalMessageSearch().apply {
            addAccountId(account.id)
            addAllowedFolder(defaultFolderProvider.getDefaultFolder(account.id))
        }
    }

    private fun bindNativeHomeHostPalette() {
        val ui = reverbUiEnvironment()
        findViewById<View>(R.id.message_list_divider)?.setBackgroundColor(ui.colors.outlineVariant)
        findViewById<ProgressBar>(R.id.message_list_progress)?.let { progress ->
            val recipe = ui.appearance.listDecorations.pendingSave
            val ink = ColorStateList.valueOf(recipe.spinnerColor(ui.colors))
            progress.progressTintList = ink
            progress.indeterminateTintList = ink
            progress.progressBackgroundTintList = ColorStateList.valueOf(recipe.overlayColor(ui.colors))
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        activeHandlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
        super.onConfigurationChanged(newConfig)
        bindNativeHomeHostPalette()
    }

    public override fun onResume() {
        super.onResume()
        bindNativeHomeHostPalette()

        if (messageListActivityConfig == null) {
            messageListActivityConfig = MessageListActivityConfig.create(generalSettingsManager)
        } else if (messageListActivityConfig != MessageListActivityConfig.create(generalSettingsManager)) {
            recreateMessageList(this)
        }

        if (displayMode != DisplayMode.MESSAGE_VIEW) {
            onMessageListDisplayed()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        warmupResumed = true
        if (readerWarmup == ReaderWarmup.TRIMMED) readerWarmup = ReaderWarmup.PROVIDER
        if (readerWarmup == ReaderWarmup.PROVIDER) ReaderOpenQaTrace.markContext("provider-home-resumed")
        observeReaderWarmup()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touchingWindow = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touchingWindow = false
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            messageViewContainerFragment?.interruptIdleNextPreview(keepSubmitted = false)
            queueReaderWarmupIfIdle()
        }
        return handled
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (displayMode == DisplayMode.MESSAGE_VIEW) {
            messageViewContainerFragment?.let { owner ->
                previewInputOwner = WeakReference(owner)
                owner.interruptIdleNextPreview(keepSubmitted = touchingWindow)
            }
            retireSwipeOpportunity()
        }
    }

    // A vertical ScrollView fling can outlive UP. Retire the untouched reader's opportunity
    // on input or scroll, even if its first body has not yet finished drawing.
    private fun retireSwipeOpportunity() {
        val owner = messageViewContainerFragment ?: return
        if (spentSwipeOpportunity?.get() !== owner) spentSwipeOpportunity = WeakReference(owner)
        if (swipeSpareOwner != null) stopObservingReaderWarmup()
    }

    internal fun permitsIdleNextPreview(owner: MessageViewContainerFragment, allowGesture: Boolean = false, requireLayout: Boolean = true): Boolean {
        val root = owner.view ?: return false
        return owner === messageViewContainerFragment && (allowGesture || owner !== previewInputOwner?.get()) &&
            displayMode == DisplayMode.MESSAGE_VIEW && warmupResumed && (allowGesture || !touchingWindow) &&
            readerWarmup != ReaderWarmup.TRIMMED && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !isFinishing && !isDestroyed && !routeMotion.isRunning && root.isAttachedToWindow && root.isShown &&
            root.hasWindowFocus() && (!requireLayout || (root.isLaidOut && !root.isLayoutRequested))
    }

    internal fun readerForMcpFormat(): MessageViewFragment? {
        if (displayMode == DisplayMode.MESSAGE_LIST || isFinishing || isDestroyed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus() ||
            routeMotion.isRunning || touchingWindow
        ) return null
        if (isDrawerEnabled && findViewById<DrawerLayout>(R.id.navigation_drawer_layout).isDrawerVisible(GravityCompat.START)) {
            return null
        }
        return messageViewContainerFragment?.readerForMcpFormat()
    }

    internal fun requestReaderSwipeSpare(owner: MessageViewContainerFragment) {
        if (ownedReaderPool?.hasReady == true && permitsIdleNextPreview(owner, requireLayout = false)) owner.requestIdleNextPreview()
        if (swipeSpareOwner != null || !ownsSwipeOpportunity(owner)) return
        swipeSpareOwner = owner
        observeWarmupDraw()
        warmupObserver?.addOnScrollChangedListener(swipeScrollChanged)
        owner.view?.postInvalidateOnAnimation()
    }

    private fun ownsSwipeOpportunity(owner: MessageViewContainerFragment): Boolean =
        owner === messageViewContainerFragment && owner !== spentSwipeOpportunity?.get() &&
            displayMode == DisplayMode.MESSAGE_VIEW && warmupResumed && !touchingWindow &&
            readerWarmup != ReaderWarmup.TRIMMED && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            ownedReaderPool?.canWarmForSwipe == true

    private fun swipeSpareReadiness(owner: MessageViewContainerFragment): SwipeSpareReadiness {
        if (!ownsSwipeOpportunity(owner)) return SwipeSpareReadiness.RETIRE
        val root = owner.view ?: return SwipeSpareReadiness.RETIRE
        if (!root.isAttachedToWindow || !root.isShown || !root.hasWindowFocus()) return SwipeSpareReadiness.RETIRE
        // Mounting neighboring pages and updating the selected header can request another layout
        // after the idle candidate was queued. Observe that draw before rechecking eligibility.
        if (!root.isLaidOut || root.isLayoutRequested || routeMotion.isRunning) return SwipeSpareReadiness.WAIT_FOR_DRAW
        return if (owner.needsSwipeRenderer()) SwipeSpareReadiness.READY else SwipeSpareReadiness.RETIRE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) activeHandlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
        super.onWindowFocusChanged(hasFocus)
        if (readerWarmup == ReaderWarmup.PROVIDER) {
            ReaderOpenQaTrace.markContext(if (hasFocus) "provider-home-focused" else "provider-home-unfocused")
        }
        if (hasFocus) observeReaderWarmup() else {
            messageListFragment?.retirePressedRenderer()
            messageViewContainerFragment?.releasePressedRenderer()
            messageViewContainerFragment?.retireIdlePreviewOnOwnerLoss()
            touchingWindow = false
            if (swipeSpareOwner != null) retireSwipeOpportunity()
        }
    }

    override fun onStart() {
        super.onStart()

        if (contactRepository is CachingRepository) {
            (contactRepository as CachingRepository).clearCache()
        }
    }

    private fun currentWarmupList(): RecyclerView? =
        (messageListFragment as? Fragment)?.view?.findViewById<RecyclerView>(R.id.message_list)

    private fun canWarmReader(): Boolean {
        // The inbox may be idle while a retained reader is rendering in the other pane.
        // The list still reports IDLE during a held row press and while its pane slides back in.
        return when {
            touchingWindow -> blockedWarmup("provider-block-touch")
            routeMotion.isRunning -> blockedWarmup("provider-block-route")
            messageViewContainerFragment != null -> blockedWarmup("provider-block-reader")
            else -> canWarmDrawnList(drawnWarmupList ?: return blockedWarmup("provider-block-no-drawn-list"))
        }
    }

    private fun canWarmDrawnList(list: RecyclerView): Boolean = when {
        !warmupResumed || isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ->
            blockedWarmup("provider-block-lifecycle")
        displayMode == DisplayMode.MESSAGE_VIEW || list !== currentWarmupList() -> blockedWarmup("provider-block-pane")
        !list.isAttachedToWindow || !list.isShown -> blockedWarmup("provider-block-hidden")
        !list.hasWindowFocus() -> blockedWarmup("provider-block-focus")
        !list.isLaidOut || list.isLayoutRequested || list.isComputingLayout -> blockedWarmup("provider-block-layout")
        list.scrollState != RecyclerView.SCROLL_STATE_IDLE -> blockedWarmup("provider-block-scroll")
        drawerMotionState != DrawerLayout.STATE_IDLE -> blockedWarmup("provider-block-drawer-motion")
        isDrawerEnabled && findViewById<DrawerLayout>(R.id.navigation_drawer_layout).isDrawerVisible(GravityCompat.START) ->
            blockedWarmup("provider-block-drawer-open")
        !itemAnimationsIdle(list) -> blockedWarmup("provider-block-item-animation")
        else -> true
    }

    private var lastQaWarmupObstruction: String? = null

    private fun blockedWarmup(reason: String): Boolean {
        if (readerWarmup == ReaderWarmup.PROVIDER && reason != lastQaWarmupObstruction) {
            ReaderOpenQaTrace.contextTrace()?.let { trace ->
                lastQaWarmupObstruction = reason
                trace.mark(reason)
            }
        }
        return false
    }

    private fun itemAnimationsIdle(list: RecyclerView): Boolean {
        val animator = list.itemAnimator ?: return true
        if (!animator.isRunning) return true
        if (warmupAnimator !== animator) {
            clearItemAnimationWakeup()
            val owner = WeakReference(this)
            warmupAnimator = animator
            animationWakeupOwner = owner
            animator.isRunning {
                owner.get()?.let { home ->
                    home.clearItemAnimationWakeup()
                    home.queueReaderWarmupIfIdle()
                }
            }
        }
        return false
    }

    private fun clearItemAnimationWakeup() {
        // ItemAnimator owns the one-shot until completion and has no listener removal API.
        animationWakeupOwner?.clear()
        animationWakeupOwner = null
        warmupAnimator = null
    }

    private fun observeReaderWarmup() {
        if (!warmupResumed || readerWarmup == ReaderWarmup.DONE || readerWarmup == ReaderWarmup.TRIMMED ||
            displayMode == DisplayMode.MESSAGE_VIEW
        ) return
        if (readerWarmup == ReaderWarmup.FAILED) readerWarmup = ReaderWarmup.PROVIDER
        observeWarmupDraw()
        queueReaderWarmupIfIdle()
    }

    private fun observeWarmupDraw() {
        if (warmupObserver == null) {
            warmupObserver = window.decorView.viewTreeObserver.also { it.addOnPreDrawListener(warmupPreDraw) }
        }
    }

    private fun queueReaderWarmupIfIdle() {
        val owner = swipeSpareOwner
        if (owner != null) {
            when (swipeSpareReadiness(owner)) {
                SwipeSpareReadiness.RETIRE -> {
                    stopObservingReaderWarmup()
                    return
                }
                SwipeSpareReadiness.WAIT_FOR_DRAW -> return
                SwipeSpareReadiness.READY -> Unit
            }
        } else if ((readerWarmup != ReaderWarmup.PROVIDER && readerWarmup != ReaderWarmup.SPARE) || !canWarmReader()) return
        if (warmupIdleQueued) return
        warmupIdleQueued = true
        lastQaWarmupObstruction = null
        if (owner == null && readerWarmup == ReaderWarmup.PROVIDER) ReaderOpenQaTrace.markContext("provider-idle-queued")
        Looper.myQueue().addIdleHandler(warmupIdle)
    }

    private fun runReaderWarmup() {
        when (readerWarmup) {
            ReaderWarmup.PROVIDER -> {
                readerWarmup = ReaderWarmup.WAITING
                val cancel = observeReaderWebViewProvider(applicationContext, this) { home, success ->
                    home.finishProviderWarmup(success)
                }
                // Already-ready providers deliver synchronously, before the subscription returns.
                if (readerWarmup == ReaderWarmup.WAITING) cancelProviderListener = cancel
            }
            ReaderWarmup.SPARE -> {
                readerWarmup = ReaderWarmup.DONE
                stopObservingReaderWarmup()
                readerWebViewPool.warm()
            }
            else -> Unit
        }
    }

    private fun finishProviderWarmup(success: Boolean) {
        cancelProviderListener = null
        if (readerWarmup != ReaderWarmup.WAITING || isDestroyed) return
        if (success) {
            readerWarmup = ReaderWarmup.SPARE
            if (warmupObserver != null) window.decorView.post(providerReadyWakeup)
        } else {
            // Re-arm only on the next resume, focus gain or list display, never on each pre-draw.
            stopObservingReaderWarmup()
            readerWarmup = ReaderWarmup.FAILED
        }
    }

    private fun stopObservingReaderWarmup() {
        lastQaWarmupObstruction = null
        cancelProviderListener?.invoke()
        cancelProviderListener = null
        if (readerWarmup == ReaderWarmup.WAITING) readerWarmup = ReaderWarmup.PROVIDER
        window.decorView.removeCallbacks(providerReadyWakeup)
        clearItemAnimationWakeup()
        warmupObserver?.takeIf { it.isAlive }?.let {
            it.removeOnPreDrawListener(warmupPreDraw)
            if (swipeSpareOwner != null) it.removeOnScrollChangedListener(swipeScrollChanged)
        }
        swipeSpareOwner = null
        warmupObserver = null
        drawnWarmupList?.removeOnScrollListener(warmupScrollListener)
        drawnWarmupList = null
        if (warmupIdleQueued) Looper.myQueue().removeIdleHandler(warmupIdle)
        warmupIdleQueued = false
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // A provider reply or an already queued idle callback must not recreate a discarded spare.
            stopObservingReaderWarmup()
            readerWarmup = ReaderWarmup.TRIMMED
            ownedReaderPool?.trim()
            messageViewContainerFragment?.retireIdlePreviewOnOwnerLoss()
            messageListFragment?.retirePressedRenderer()
        }
    }

    override fun onDestroy() {
        stopObservingReaderWarmup()
        super.onDestroy()
        ownedReaderPool?.close()
    }

    public override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putSerializable(STATE_DISPLAY_MODE, displayMode)
        outState.putBoolean(STATE_MESSAGE_VIEW_ONLY, messageViewOnly)
        outState.putBoolean(STATE_MESSAGE_LIST_WAS_DISPLAYED, messageListWasDisplayed)
    }

    public override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)

        messageViewOnly = savedInstanceState.getBoolean(STATE_MESSAGE_VIEW_ONLY)
        messageListWasDisplayed = savedInstanceState.getBoolean(STATE_MESSAGE_LIST_WAS_DISPLAYED)
    }

    private fun initializeActionBar() {
        actionBar = supportActionBar!!
        actionBar.setDisplayHomeAsUpEnabled(true)
        actionBar.setDisplayShowTitleEnabled(false)
    }

    private fun initializeDrawer() {
        if (!isDrawerEnabled) {
            val drawerLayout = findViewById<DrawerLayout>(R.id.navigation_drawer_layout)
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
            return
        }

        initializeFolderDrawer()
    }

    private fun initializeFolderDrawer() {
        navigationDrawer = DropDownDrawer(
            parent = this,
            openAccount = { accountId -> openRealAccount(accountId) },
            openAddAccount = { launchAddAccountScreen() },
            openFolder = { accountId, folderId -> openFolder(accountId, folderId) },
            openUnifiedFolder = { role -> openUnifiedFolder(role) },
            openManageFolders = { accountId -> ManageFoldersActivity.launch(this, accountId) },
            openSettings = { SettingsActivity.launch(this) },
            createDrawerListener = { createDrawerListener() },
        )
    }

    private fun createDrawerListener(): DrawerListener {
        return object : DrawerListener {
            override fun onDrawerClosed(drawerView: View) {
                if (openFolderTransaction != null) {
                    commitOpenFolderTransaction()
                }
            }

            override fun onDrawerStateChanged(newState: Int) {
                drawerMotionState = newState
                if (newState == DrawerLayout.STATE_IDLE) queueReaderWarmupIfIdle()
            }

            override fun onDrawerOpened(drawerView: View) {
                collapseSearchView()
                messageListFragment?.finishActionMode()
            }

            override fun onDrawerSlide(drawerView: View, slideOffset: Float) = Unit
        }
    }

    private fun openFolder(accountId: AccountId, folderId: Long) {
        if (displayMode == DisplayMode.SPLIT_VIEW) {
            removeMessageViewContainerFragment()
            showMessageViewPlaceHolder()
        }

        val search = LocalMessageSearch()
        search.addAccountId(accountId)
        search.addAllowedFolder(folderId)

        performSearch(search)
    }

    private fun openFolderImmediately(accountId: AccountId, folderId: Long) {
        openFolder(accountId, folderId)
        commitOpenFolderTransaction()
    }

    private fun commitOpenFolderTransaction() {
        openFolderTransaction!!.commit()
        openFolderTransaction = null

        messageListFragment!!.setFullyActive()

        onMessageListDisplayed()
    }

    private fun openUnifiedFolder(role: FolderRole) {
        actionDisplaySearch(
            this,
            LocalMessageSearch.createUnifiedSearch(role),
            false,
            false,
        )
    }

    private fun launchAddAccountScreen() {
        FeatureLauncherActivity.launch(
            context = this,
            target = FeatureLauncherTarget.AccountSetup,
        )
    }

    fun openRealAccount(accountId: AccountId) {
        if (accountId == UnifiedAccountId) {
            openUnifiedFolder(FolderRole.INBOX)
        } else {
            val account = accountManager.findById(accountId) ?: return
            val folderId = defaultFolderProvider.getDefaultFolder(accountId)

            val search = LocalMessageSearch()
            search.addAllowedFolder(folderId)
            search.addAccountId(accountId)
            if (folderId == account.autoExpandFolderId) {
                performSearch(search)
            } else {
                actionDisplaySearch(this, search, noThreading = false, newTask = false)
            }
        }
    }

    private fun performSearch(search: LocalMessageSearch) {
        initializeFromLocalSearch(search)

        val fragmentManager = supportFragmentManager

        check(!(BuildConfig.DEBUG && fragmentManager.backStackEntryCount > 0)) {
            "Don't call performSearch() while there are fragments on the back stack"
        }

        val openFolderTransaction = fragmentManager.beginTransaction().withRouteMotion()
        val messageListFragment = messageListFragmentFactory.newInstance(
            search = search,
            isThreadDisplay = false,
            threadedList = generalSettingsManager.getConfig().display.inboxSettings.isThreadedViewEnabled,
            allowThreading = true,
        )
        openFolderTransaction.replace(R.id.message_list_container, messageListFragment as Fragment)

        this.messageListFragment = messageListFragment
        this.openFolderTransaction = openFolderTransaction
    }

    protected open val isDrawerEnabled: Boolean = true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        var eventHandled = false
        if (event.action == KeyEvent.ACTION_DOWN && isSearchViewCollapsed()) {
            val owner = messageViewContainerFragment
            owner?.let {
                previewInputOwner = WeakReference(it)
                it.interruptIdleNextPreview(keepSubmitted = true)
            }
            try {
                eventHandled = onCustomKeyDown(event)
            } finally {
                owner?.interruptIdleNextPreview(keepSubmitted = false)
            }
        }

        if (!eventHandled) {
            eventHandled = super.dispatchKeyEvent(event)
        }

        return eventHandled
    }

    @Suppress("NestedBlockDepth")
    private fun handleOnBackPressed(callback: OnBackPressedCallback) {
        val drawer = navigationDrawer
        val currentAccount = account
        val currentSearch = search

        if (isDrawerEnabled && drawer?.isOpen == true) {
            drawer.close()
        } else if (displayMode == DisplayMode.MESSAGE_VIEW) {
            if (messageViewOnly) {
                finish()
            } else {
                showMessageList()
            }
        } else if (!isSearchViewCollapsed()) {
            collapseSearchView()
        } else if (isDrawerEnabled && currentAccount != null && supportFragmentManager.backStackEntryCount == 0) {
            if (generalSettingsManager.getConfig().display.inboxSettings.isShowUnifiedInbox) {
                if (currentSearch?.unifiedFolderRole != FolderRole.INBOX) {
                    openUnifiedFolder(FolderRole.INBOX)
                } else {
                    dispatchOnBackPressed(callback)
                }
            } else {
                val defaultFolderId = defaultFolderProvider.getDefaultFolder(currentAccount.id)
                val currentFolder = if (singleFolderMode) currentSearch?.folderIds?.firstOrNull() else null
                if (currentFolder == null || defaultFolderId != currentFolder) {
                    openFolderImmediately(currentAccount.id, defaultFolderId)
                } else {
                    dispatchOnBackPressed(callback)
                }
            }
        } else {
            dispatchOnBackPressed(callback)
        }
    }

    /**
     * Dispatch back press to the system
     */
    private fun dispatchOnBackPressed(callback: OnBackPressedCallback) {
        callback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        callback.isEnabled = true
    }

    /**
     * Handle hotkeys
     *
     * This method is called by [.dispatchKeyEvent] before any view had the chance to consume this key event.
     *
     * @return `true` if this event was consumed.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount")
    private fun onCustomKeyDown(event: KeyEvent): Boolean {
        if (!event.hasNoModifiers()) return false

        when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                onDeleteHotKey()
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                return if (messageViewContainerFragment != null && displayMode == DisplayMode.MESSAGE_VIEW) {
                    showPreviousMessage()
                } else {
                    false
                }
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                return if (messageViewContainerFragment != null && displayMode == DisplayMode.MESSAGE_VIEW) {
                    showNextMessage()
                } else {
                    false
                }
            }
        }

        when (if (event.unicodeChar != 0) event.unicodeChar.toChar() else null) {
            'c' -> {
                messageListFragment!!.onCompose()
                return true
            }

            'o' -> {
                messageListFragment!!.onCycleSort()
                return true
            }

            'i' -> {
                messageListFragment!!.onReverseSort()
                return true
            }

            'd' -> {
                onDeleteHotKey()
                return true
            }

            's' -> {
                messageListFragment!!.toggleMessageSelect()
                return true
            }

            'g' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment!!.onToggleFlagged()
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onToggleFlagged()
                }
                return true
            }

            'm' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment!!.onMove()
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onMove()
                }
                return true
            }

            'v' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment!!.onArchive()
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onArchive()
                }
                return true
            }

            'y' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment!!.onCopy()
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onCopy()
                }
                return true
            }

            'z' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment!!.onToggleRead()
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onToggleRead()
                }
                return true
            }

            'f' -> {
                if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onForward()
                }
                return true
            }

            'a' -> {
                if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onReplyAll()
                }
                return true
            }

            'r' -> {
                if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onReply()
                }
                return true
            }

            'j', 'p' -> {
                if (messageViewContainerFragment != null) {
                    showPreviousMessage()
                }
                return true
            }

            'n', 'k' -> {
                if (messageViewContainerFragment != null) {
                    showNextMessage()
                }
                return true
            }
        }

        return false
    }

    private fun onDeleteHotKey() {
        if (displayMode == DisplayMode.MESSAGE_LIST) {
            messageListFragment!!.onDelete()
        } else if (messageViewContainerFragment != null) {
            messageViewContainerFragment!!.onDelete()
        }
    }


    @Suppress("NestedBlockDepth")
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val id = item.itemId
        if (id == android.R.id.home) {
            if (displayMode != DisplayMode.MESSAGE_VIEW && !isAdditionalMessageListDisplayed) {
                if (isDrawerEnabled) {
                    if (navigationDrawer!!.isOpen) {
                        navigationDrawer!!.close()
                    } else {
                        navigationDrawer!!.open()
                    }
                } else {
                    finish()
                }
            } else {
                goBack()
            }
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    private fun isSearchViewCollapsed(): Boolean {
        return messageListFragment?.isSearchViewCollapsed() ?: true
    }

    private fun collapseSearchView() {
        messageListFragment?.collapseSearchView()
    }

    private fun setActionBarTitle(title: String, subtitle: String? = null) {
        findViewById<NativeMailToolbar>(R.id.toolbar).setHeading(title, subtitle)
    }

    override fun setMessageListTitle(title: String, subtitle: String?) {
        if (displayMode != DisplayMode.MESSAGE_VIEW) {
            setActionBarTitle(title, subtitle)
        }
    }

    override fun setMessageListProgressEnabled(enable: Boolean) {
        progressBar!!.visibility = if (enable) View.VISIBLE else View.INVISIBLE
    }

    override fun setMessageListProgress(level: Int) {
        progressBar!!.progress = level
    }

    override fun canStageRowDocument(): Boolean = displayMode == DisplayMode.MESSAGE_LIST &&
        messageViewContainerFragment == null && warmupResumed && !routeMotion.isRunning &&
        drawerMotionState == DrawerLayout.STATE_IDLE && (!isDrawerEnabled ||
            !findViewById<DrawerLayout>(R.id.navigation_drawer_layout).isDrawerVisible(GravityCompat.START))

    override fun readerOwnsDocument(reference: MessageReference): Boolean =
        messageViewContainerFragment?.ownsReaderDocument(reference) == true

    override fun listOwnsPressedDocument(reference: MessageReference): Boolean =
        messageListFragment?.ownsPressedDocument(reference) == true

    protected fun bindReaderPressPreparationForQa(preparation: ReaderPressPreparationQa?) {
        (messageListFragment as? LegacyMessageListFragment)?.readerPressPreparationQa = preparation
    }

    protected fun ownsReaderPressPreparationForQa(preparation: ReaderPressPreparationQa): Boolean =
        (messageListFragment as? LegacyMessageListFragment)?.readerPressPreparationQa === preparation

    protected fun armReaderPagerQa(timing: ReaderPagerQaTiming): Boolean =
        messageViewContainerFragment?.armPagerQa(timing) == true

    protected fun ownsReaderPagerQaStatus(timing: ReaderPagerQaTiming): Boolean =
        messageViewContainerFragment?.ownsPagerQaStatus(timing) == true

    protected fun retireReaderPagerQa(timing: ReaderPagerQaTiming) {
        messageViewContainerFragment?.retirePagerQa(timing)
    }

    private var pendingHandlerTrace: ReaderOpenQaTrace.Trace? = null
    private var activeHandlerTiming: ReaderHandlerQaTiming? = null

    /** Calls the ordinary handler exactly once within this activity's one-shot QA scope. */
    protected fun withReaderHandlerTimingForQa(timing: ReaderHandlerQaTiming, open: () -> Unit) {
        val trace = ReaderOpenQaTrace.handlerTrace(timing)
        if (trace == null || pendingHandlerTrace != null) {
            pendingHandlerTrace?.handlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.ROUTE_REPLACED)
            timing.invalidate(ReaderHandlerQaTiming.Reason.TRACE_UNAVAILABLE)
            open()
            return
        }
        pendingHandlerTrace = trace
        try {
            open()
        } finally {
            if (pendingHandlerTrace === trace) pendingHandlerTrace = null
            timing.handlerReturned()
        }
    }

    override fun openMessage(messageReference: MessageReference) {
        val handlerTrace = pendingHandlerTrace
        pendingHandlerTrace = null
        activeHandlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.ROUTE_REPLACED)
        activeHandlerTiming = handlerTrace?.handlerTiming
        val account = accountManager.findById(messageReference.accountId) ?: error("Account not found")
        val folderId = messageReference.folderId

        val draftsFolderId = account.draftsFolderId
        if (draftsFolderId != null && folderId == draftsFolderId) {
            displayMode = DisplayMode.MESSAGE_LIST
            MessageActions.actionEditDraft(this, messageReference)
        } else {
            val fragment = MessageViewContainerFragment.newInstance(
                reference = messageReference,
                isShowAccountIndicator = isShowAccountIndicator,
            )
            val selectedTrace = handlerTrace?.takeIf { trace ->
                val home = java.lang.ref.WeakReference(this)
                val route = java.lang.ref.WeakReference(fragment)
                trace.handlerTiming?.routeCreated(messageReference) {
                    val currentHome = home.get()
                    val currentRoute = route.get()
                    currentHome != null && currentRoute != null &&
                        currentHome.messageViewContainerFragment === currentRoute && currentRoute.isAdded &&
                        currentRoute.isActive && currentRoute.messageReference == messageReference &&
                        currentHome.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && currentHome.hasWindowFocus()
                } == true
            }
            fragment.startSelectedMessageLoad(
                messageReference, messageListFragment?.takePressedDocument(messageReference), selectedTrace,
            )
            messageListFragment?.transferPressedRenderer(messageReference, fragment)
            // Supply the current mailbox before the pager installs its initial adapter.
            messageListFragment?.let { fragment.setViewModel(it.legacyViewModel) }
            supportFragmentManager.commitNow {
                replace(R.id.message_view_container, fragment, FRAGMENT_TAG_MESSAGE_VIEW_CONTAINER)
            }

            messageViewContainerFragment = fragment

            if (displayMode == DisplayMode.SPLIT_VIEW) {
                fragment.isActive = true
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    val reader = findViewById<View>(R.id.message_view_container)
                    routeMotion.enterReader(reader, reader.layoutDirection)
                }
            } else {
                showMessageView()
            }
        }

        collapseSearchView()
    }

    override fun onForward(messageReference: MessageReference, decryptionResultForReply: Parcelable?) {
        MessageActions.actionForward(this, messageReference, decryptionResultForReply)
    }

    override fun onForwardAsAttachment(messageReference: MessageReference, decryptionResultForReply: Parcelable?) {
        MessageActions.actionForwardAsAttachment(this, messageReference, decryptionResultForReply)
    }

    override fun onEditAsNewMessage(messageReference: MessageReference) {
        MessageActions.actionEditDraft(this, messageReference)
    }

    override fun onReply(messageReference: MessageReference, decryptionResultForReply: Parcelable?) {
        MessageActions.actionReply(this, messageReference, false, decryptionResultForReply)
    }

    override fun onReplyAll(messageReference: MessageReference, decryptionResultForReply: Parcelable?) {
        MessageActions.actionReply(this, messageReference, true, decryptionResultForReply)
    }

    override fun onCompose(accountId: AccountId?) {
        MessageActions.actionCompose(this, accountId)
    }

    override fun onBackStackChanged() {
        findFragments()
        messageListFragment?.setFullyActive()

        if (isDrawerEnabled && !isAdditionalMessageListDisplayed) {
            unlockDrawer()
        }

        if (displayMode == DisplayMode.SPLIT_VIEW) {
            showMessageViewPlaceHolder()
        }
    }

    private fun addMessageListFragment(fragment: MessageListFragmentBridgeContract) {
        messageListFragment?.isActive = false

        supportFragmentManager.commit {
            withRouteMotion()
            replace(R.id.message_list_container, fragment as Fragment)

            setReorderingAllowed(true)

            if (supportFragmentManager.backStackEntryCount == 0) {
                addToBackStack(FIRST_FRAGMENT_TRANSACTION)
            } else {
                addToBackStack(null)
            }
        }

        messageListFragment = fragment
        fragment.setFullyActive()

        if (isDrawerEnabled) {
            lockDrawer()
        }
    }

    override fun onSearchRequested(): Boolean {
        if (displayMode == DisplayMode.MESSAGE_VIEW) {
            return false
        }

        messageListFragment?.expandSearchView()
        return true
    }

    override fun startSearch(query: String, accountId: AccountId?, folderId: Long?): Boolean {
        // If this search was started from a MessageList of a single folder, pass along that folder info
        // so that we can enable remote search.
        val appData = if (accountId != null && folderId != null) {
            Bundle().apply {
                putString(EXTRA_SEARCH_ACCOUNT, accountId.toString())
                putLong(EXTRA_SEARCH_FOLDER, folderId)
            }
        } else {
            // TODO Handle the case where we're searching from within a search result.
            null
        }
        val searchIntent = Intent(this, MessageSearchActivity::class.java).apply {
            action = Intent.ACTION_SEARCH
            putExtra(SearchManager.QUERY, query)
            putExtra(SearchManager.APP_DATA, appData)
        }
        startActivity(searchIntent)

        return true
    }

    override fun startSupportActionMode(callback: ActionMode.Callback): ActionMode? {
        collapseSearchView()
        return nativeSelectionModes.start(callback)
    }

    override fun showThread(accountId: AccountId, threadRootId: Long) {
        showMessageViewPlaceHolder()

        val tmpSearch = LocalMessageSearch().apply {
            id = search?.id ?: accountId
            addAccountId(accountId)
            and(MessageSearchField.THREAD_ID, threadRootId.toString(), SearchAttribute.EQUALS)
        }

        initializeFromLocalSearch(tmpSearch)

        val fragment = messageListFragmentFactory.newInstance(
            search = tmpSearch,
            isThreadDisplay = true,
            threadedList = false,
            allowThreading = false,
        )
        addMessageListFragment(fragment)
    }

    private fun showMessageViewPlaceHolder() {
        removeMessageViewContainerFragment()

        // Add placeholder fragment if necessary
        val fragmentManager = supportFragmentManager
        if (fragmentManager.findFragmentByTag(FRAGMENT_TAG_PLACEHOLDER) == null) {
            val fragmentTransaction = fragmentManager.beginTransaction()
            fragmentTransaction.replace(R.id.message_view_container, messageViewPlaceHolder!!, FRAGMENT_TAG_PLACEHOLDER)
            fragmentTransaction.commit()
        }

        messageListFragment!!.setActiveMessage(null)
    }

    private fun removeMessageViewContainerFragment() {
        if (swipeSpareOwner != null) stopObservingReaderWarmup()
        if (messageViewContainerFragment != null) {
            val fragmentTransaction = supportFragmentManager.beginTransaction()
            fragmentTransaction.remove(messageViewContainerFragment!!)
            messageViewContainerFragment = null
            fragmentTransaction.commit()

            showDefaultTitleView()
        }
    }

    private fun removeMessageListFragment() {
        val fragmentTransaction = supportFragmentManager.beginTransaction()
        fragmentTransaction.remove(messageListFragment!! as Fragment)
        messageListFragment = null
        fragmentTransaction.commit()
    }

    override fun goBack() {
        onBackPressedDispatcher.onBackPressed()
    }

    override fun setActiveMessage(messageReference: MessageReference) {
        val messageListFragment = checkNotNull(messageListFragment)

        messageListFragment.setActiveMessage(messageReference)
    }

    override fun performNavigationAfterMessageRemoval() {
        when (generalSettingsManager.getConfig().interaction.messageViewPostRemoveNavigation) {
            PostRemoveNavigation.ReturnToMessageList.name -> returnToMessageList()
            PostRemoveNavigation.ShowPreviousMessage.name -> showPreviousMessageOrReturn()
            PostRemoveNavigation.ShowNextMessage.name -> showNextMessageOrReturn()
        }
    }

    override fun performNavigationAfterMarkAsUnread() {
        when (generalSettingsManager.getConfig().interaction.messageViewPostMarkAsUnreadNavigation) {
            PostMarkAsUnreadNavigation.StayOnCurrentMessage -> Unit
            PostMarkAsUnreadNavigation.ReturnToMessageList -> returnToMessageList()
        }
    }

    private fun returnToMessageList() {
        if (displayMode == DisplayMode.SPLIT_VIEW) {
            showMessageViewPlaceHolder()
        } else {
            showMessageList()
        }
    }

    private fun showPreviousMessageOrReturn() {
        if (!showPreviousMessage()) {
            returnToMessageList()
        }
    }

    private fun showNextMessageOrReturn() {
        if (!showNextMessage()) {
            returnToMessageList()
        }
    }

    override fun setProgress(enable: Boolean) {
        setProgressBarIndeterminateVisibility(enable)
    }

    private fun showNextMessage(): Boolean {
        val messageViewContainerFragment = checkNotNull(messageViewContainerFragment)

        return messageViewContainerFragment.showNextMessage()
    }

    private fun showPreviousMessage(): Boolean {
        val messageViewContainerFragment = checkNotNull(messageViewContainerFragment)

        return messageViewContainerFragment.showPreviousMessage()
    }

    private fun showMessageList() {
        messageViewOnly = false
        messageListWasDisplayed = true
        displayMode = DisplayMode.MESSAGE_LIST

        messageViewContainerFragment?.isActive = false
        messageListFragment!!.isActive = true
        messageListFragment!!.setActiveMessage(null)

        switchPane(0)
        removeMessageViewContainerFragment()
        messageListFragment?.onFullyActive()

        setDrawerLockState()

        showDefaultTitleView()

        onMessageListDisplayed()
    }

    private fun setDrawerLockState() {
        if (!isDrawerEnabled) return

        if (isAdditionalMessageListDisplayed) {
            lockDrawer()
        } else {
            unlockDrawer()
        }
    }

    private fun showMessageView() {
        val messageViewContainerFragment = checkNotNull(this.messageViewContainerFragment)

        displayMode = DisplayMode.MESSAGE_VIEW
        stopObservingReaderWarmup()
        messageListFragment?.isActive = false
        messageViewContainerFragment.isActive = true

        switchPane(1)

        if (isDrawerEnabled) {
            lockDrawer()
        }

        showMessageTitleView()
    }

    private fun showDefaultTitleView() {
        if (messageListFragment != null) {
            messageListFragment!!.updateTitle()
        }
    }

    internal fun usesFullscreenReaderToolbar() = displayMode == DisplayMode.MESSAGE_VIEW

    private fun showMessageTitleView() {
        setActionBarTitle("")
    }

    private fun switchPane(index: Int) {
        val switcher = requireNotNull(viewSwitcher)
        if (switcher.displayedChild == index) return
        routeMotion.finish()
        switcher.displayedChild = index
        if (messageListWasDisplayed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (index == 1) {
                routeMotion.enterReader(switcher.currentView, switcher.layoutDirection)
            } else {
                routeMotion.enter(switcher.currentView, forward = false, layoutDirection = switcher.layoutDirection)
            }
        }
    }

    override fun onPause() {
        activeHandlerTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
        messageListFragment?.retirePressedRenderer()
        messageViewContainerFragment?.releasePressedRenderer()
        messageViewContainerFragment?.retireIdlePreviewOnOwnerLoss()
        warmupResumed = false
        touchingWindow = false
        stopObservingReaderWarmup()
        routeMotion.finish()
        super.onPause()
    }

    private fun onMessageListDisplayed() {
        observeReaderWarmup()
        clearNotifications()
    }

    private fun clearNotifications() {
        search?.let { messagingController.clearNotifications(it) }
    }

    private val isAdditionalMessageListDisplayed: Boolean
        get() = supportFragmentManager.backStackEntryCount > 0

    private fun lockDrawer() {
        navigationDrawer!!.lock()
        actionBar.setHomeAsUpIndicator(Icons.Outlined.ArrowBack)
    }

    private fun unlockDrawer() {
        navigationDrawer!!.unlock()
        actionBar.setHomeAsUpIndicator(Icons.Outlined.Menu)
    }

    private fun initializeFromLocalSearch(search: LocalMessageSearch) {
        this.search = search
        singleFolderMode = false

        val folderIds = search.folderIds
        account = search.resolveAccount(currentAccount = account, accountManager = accountManager)
        singleFolderMode = !search.searchAllAccounts() && folderIds.size == 1

        configureDrawer()
    }

    private fun LocalMessageSearch.firstAccount(): LegacyAccount? {
        return if (searchAllAccounts()) {
            val defaultAccountId = getDefaultAccountId()
            defaultAccountId?.let { accountManager.findById(it) }
        } else {
            val accountId = accountIds.first()
            accountManager.findById(accountId)
        }
    }

    private fun MessageReference.toLocalSearch(): LocalMessageSearch {
        return LocalMessageSearch().apply {
            addAccountId(accountId)
            addAllowedFolder(folderId)
        }
    }

    private fun MessageListFragmentBridgeContract.setFullyActive() {
        isActive = true
        onFullyActive()
    }

    private fun configureDrawer() {
        val drawer = navigationDrawer ?: return
        val accountId = account?.id ?: return Unit.also {
            logger.warn(TAG) { "The account property is null. Skipping drawer configuration. " }
        }
        drawer.selectAccount(accountId)

        search?.let { search ->
            when {
                singleFolderMode -> search.getFolderIdAtIndexOrNull(0)?.let { folderId ->
                    drawer.selectFolder(
                        accountId = search.getFirstAccountId(),
                        folderId = folderId,
                    )
                }

                // Don't select any item in the drawer because the unified folder is displayed,
                // but not listed in the drawer
                search.isUnified &&
                    !generalSettingsManager.getConfig().display.inboxSettings.isShowUnifiedInbox -> drawer.deselect()

                else -> search.unifiedFolderRole?.let { drawer.selectUnifiedFolder(it) }
            }
        } ?: logger.warn(TAG) { "Couldn't select folder for $accountId as LocalSearch is null." }
    }

    private fun createSearchAccount(): SearchAccount {
        return SearchAccount.createUnifiedInboxSearch(
            title = coreResourceProvider.unifiedInboxTitle(),
            detail = coreResourceProvider.unifiedInboxDetail(),
        )
    }

    internal enum class DisplayMode {
        MESSAGE_LIST,
        MESSAGE_VIEW,
        SPLIT_VIEW,
    }

    private class LaunchData(
        val search: LocalMessageSearch,
        val account: LegacyAccount? = null,
        val messageReference: MessageReference? = null,
        val noThreading: Boolean = false,
        val messageViewOnly: Boolean = false,
    )

    companion object : KoinComponent {
        /**
         * Resolve the non-split display mode.
         *
         * The intent's message reference is only opened on first launch (see [initializeFragments]), so when
         * restoring, [DisplayMode.MESSAGE_VIEW] is only valid if a message view fragment was actually restored.
         */
        @VisibleForTesting
        internal fun resolveDisplayMode(
            savedMode: DisplayMode?,
            isRestoring: Boolean,
            hasMessageView: Boolean,
            hasMessageReference: Boolean,
        ): DisplayMode = when {
            savedMode == DisplayMode.MESSAGE_LIST -> DisplayMode.MESSAGE_LIST
            hasMessageView -> DisplayMode.MESSAGE_VIEW
            !isRestoring && hasMessageReference -> DisplayMode.MESSAGE_VIEW
            else -> DisplayMode.MESSAGE_LIST
        }

        private const val EXTRA_SEARCH = "search_bytes"
        private const val EXTRA_NO_THREADING = "no_threading"

        private const val ACTION_SHORTCUT = "shortcut"
        private const val EXTRA_FOLDER_TYPE = "folder_type"

        const val EXTRA_ACCOUNT = "account_uuid"
        private const val EXTRA_MESSAGE_REFERENCE = "message_reference"
        private const val EXTRA_MESSAGE_VIEW_ONLY = "message_view_only"

        // used for remote search
        const val EXTRA_SEARCH_ACCOUNT = "app.smallthings.email.legacy.search_account"
        private const val EXTRA_SEARCH_FOLDER = "app.smallthings.email.legacy.search_folder"

        private const val STATE_DISPLAY_MODE = "displayMode"
        private const val STATE_MESSAGE_VIEW_ONLY = "messageViewOnly"
        private const val STATE_MESSAGE_LIST_WAS_DISPLAYED = "messageListWasDisplayed"

        private const val FIRST_FRAGMENT_TRANSACTION = "first"
        private const val FRAGMENT_TAG_MESSAGE_VIEW_CONTAINER = "MessageViewContainerFragment"
        private const val FRAGMENT_TAG_PLACEHOLDER = "MessageViewPlaceholder"

        private val defaultFolderProvider: DefaultFolderProvider by inject()
        private val coreResourceProvider: CoreResourceProvider by inject()

        @JvmStatic
        @JvmOverloads
        fun actionDisplaySearch(
            context: Context,
            search: LocalMessageSearch?,
            noThreading: Boolean,
            newTask: Boolean,
            clearTop: Boolean = true,
        ) {
            context.startActivity(intentDisplaySearch(context, search, noThreading, newTask, clearTop))
        }

        @JvmStatic
        fun intentDisplaySearch(
            context: Context?,
            search: LocalMessageSearch?,
            noThreading: Boolean,
            newTask: Boolean,
            clearTop: Boolean,
        ): Intent {
            return Intent(context, MessageHomeActivity::class.java).apply {
                if (search != null) {
                    putExtra(EXTRA_SEARCH, LocalMessageSearchSerializer.serialize(search))
                }
                putExtra(EXTRA_NO_THREADING, noThreading)

                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

                if (clearTop) addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun createUnifiedInboxIntent(
            context: Context,
            accountId: AccountId,
        ): Intent {
            return Intent(context, MessageHomeActivity::class.java).apply {
                val search = SearchAccount.createUnifiedInboxSearch(
                    title = coreResourceProvider.unifiedInboxTitle(),
                    detail = coreResourceProvider.unifiedInboxDetail(),
                ).relatedSearch

                putExtra(EXTRA_ACCOUNT, accountId.toString())
                putExtra(EXTRA_SEARCH, LocalMessageSearchSerializer.serialize(search))
                putExtra(EXTRA_NO_THREADING, false)

                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun createNewMessagesIntent(context: Context, accountId: AccountId): Intent {
            val search = LocalMessageSearch().apply {
                id = accountId
                type = LocalMessageSearchType.NewMessages
                addAccountId(accountId)
                and(MessageSearchField.NEW_MESSAGE, "1", SearchAttribute.EQUALS)
            }

            return intentDisplaySearch(context, search, noThreading = false, newTask = true, clearTop = true)
        }

        @JvmStatic
        fun shortcutIntent(context: Context, accountId: AccountId, folderType: FolderType): Intent {
            return Intent(context, MessageHomeActivity::class.java).apply {
                action = ACTION_SHORTCUT
                putExtra(EXTRA_ACCOUNT, accountId.toString())
                putExtra(EXTRA_FOLDER_TYPE, folderType.name)

                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        @JvmStatic
        fun shortcutIntentForAccount(context: Context, accountUuid: String): Intent {
            return Intent(context, MessageHomeActivity::class.java).apply {
                action = ACTION_SHORTCUT
                putExtra(EXTRA_ACCOUNT, accountUuid)

                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun actionDisplayMessageIntent(
            context: Context,
            messageReference: MessageReference,
            openInUnifiedInbox: Boolean = false,
            messageViewOnly: Boolean = false,
        ): Intent {
            return actionDisplayMessageTemplateIntent(context, openInUnifiedInbox, messageViewOnly).apply {
                putExtra(EXTRA_MESSAGE_REFERENCE, messageReference.toIdentityString())
            }
        }

        fun actionDisplayMessageTemplateIntent(
            context: Context,
            openInUnifiedInbox: Boolean,
            messageViewOnly: Boolean,
        ): Intent {
            return Intent(context, MessageHomeActivity::class.java).apply {
                if (openInUnifiedInbox) {
                    val search = SearchAccount.createUnifiedInboxSearch(
                        title = coreResourceProvider.unifiedInboxTitle(),
                        detail = coreResourceProvider.unifiedInboxDetail(),
                    ).relatedSearch
                    putExtra(EXTRA_SEARCH, LocalMessageSearchSerializer.serialize(search))
                }

                putExtra(EXTRA_MESSAGE_VIEW_ONLY, messageViewOnly)

                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        fun actionDisplayMessageTemplateFillIntent(messageReference: MessageReference): Intent {
            return Intent().apply {
                putExtra(EXTRA_MESSAGE_REFERENCE, messageReference.toIdentityString())
            }
        }

        @JvmStatic
        fun launch(context: Context) {
            val intent = Intent(context, MessageHomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }

            context.startActivity(intent)
        }

        @JvmStatic
        fun launch(context: Context, accountId: AccountId) {
            val folderId = defaultFolderProvider.getDefaultFolder(accountId)

            val search = LocalMessageSearch().apply {
                addAllowedFolder(folderId)
                addAccountId(accountId)
            }

            actionDisplaySearch(context, search, noThreading = false, newTask = false)
        }

        /**
         * Display the default folder of a given account.
         */
        fun launch(context: Context, accountUuid: String) {
            val intent = shortcutIntentForAccount(context, accountUuid)
            context.startActivity(intent)
        }

        @JvmStatic
        fun recreateMessageList(context: Context) {
            val intent = Intent(context, MessageHomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }

            context.startActivity(intent)
        }
    }
}

private fun Intent.hasByteArrayExtra(name: String): Boolean {
    return getByteArrayExtra(name) != null
}
