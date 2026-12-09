package app.smallthings.email.legacy.activity

import androidx.core.os.BundleCompat
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.controller.UiMessageDeletion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.res.Configuration
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.legacy.ui.messagelist.bindMessageListProgress
import android.os.Bundle
import android.os.Looper
import android.os.MessageQueue
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.ActionBar
import androidx.appcompat.view.ActionMode
import androidx.core.view.isGone
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.legacy.ui.base.extensions.withRouteMotion
import app.smallthings.email.compat.core.android.common.contact.CachingRepository
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.activity.compose.MessageActions
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.search.isUnified
import app.smallthings.email.legacy.search.unifiedFolderRole
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider
import app.smallthings.email.legacy.ui.messagelist.InboxSelection
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentListener
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPool
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment.MessageViewContainerListener
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment.MessageViewFragmentListener
import app.smallthings.email.legacy.ui.messageview.PlaceholderFragment
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.folder.FolderType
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
 * which currently displays either a [LegacyMessageListFragment] or a [MessageViewContainerFragment].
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
    ReaderBodyPool.Owner,
    ReverbSheetWindowOwner {

    private val deleteUndo by lazy { ViewModelProvider(this)[DeleteUndoViewModel::class.java] }
    private val deleteNotice by lazy { DeleteUndoNotice(findViewById(android.R.id.content), deleteUndo) }
    override val sheetWindowListener: View.OnAttachStateChangeListener get() = deleteNotice
    private var deleteWindowGeneration = 0L
    private val preparingDeletions = mutableSetOf<Pair<Boolean, Set<UiDeleteRow>>>()
    private val accountManager: LegacyAccountManager by inject()
    private val defaultFolderProvider: DefaultFolderProvider by inject()
    private val generalSettingsManager: GeneralSettingsManager by inject()
    private val messagingController: MessagingController by inject()
    private val contactRepository: ContactRepository by inject()
    private val coreResourceProvider: CoreResourceProvider by inject()
    private val logger: Logger by inject()
    private val getDefaultAccountId: GetDefaultAccountId by inject()

    private lateinit var adaptivePanes: AdaptiveMailPanes
    private var split = false

    private lateinit var actionBar: ActionBar

    private var navigationDrawer: DropDownDrawer? = null
    private var progressBar: ProgressBar? = null
    private var messageListFragment: LegacyMessageListFragment? = null
    private var messageViewContainerFragment: MessageViewContainerFragment? = null
    private var placeholderEnqueued = false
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
    private val routeMotion = NativeRouteMotion()
    private enum class ReaderWarmup { PENDING, DONE, TRIMMED }
    private enum class SwipeSpareReadiness { RETIRE, WAIT_FOR_DRAW, READY }
    private var readerWarmup = ReaderWarmup.PENDING
    private val inboxThemes = app.smallthings.email.legacy.ui.messageview.InboxThemePreparation()
    private val inboxLoaderFactory: MessageLoaderHelperFactory by inject()
    private var warmupResumed = false
    private var touchingWindow = false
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
            if (list != null && readerWarmup == ReaderWarmup.PENDING) {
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
            if (readerWarmup == ReaderWarmup.PENDING) ReaderOpenQaTrace.markContext("provider-idle-admitted")
            runReaderWarmup()
        } else if (readerWarmup == ReaderWarmup.PENDING) {
            ReaderOpenQaTrace.markContext("provider-idle-rejected")
        }
        false
    }
    private var ownedReaderPool: ReaderBodyPool? = null
    override val readerBodyPool: ReaderBodyPool
        get() = ownedReaderPool ?: ReaderBodyPool(this).also { ownedReaderPool = it }
    private val nativeSelectionModes by lazy {
        NativeMailActionMode.Controller(this) { findViewById(R.id.toolbar) }
    }

    private val isShowAccountIndicator: Boolean
        get() = messageListFragment?.isShowAccountIndicator ?: true

    @Suppress("ReturnCount")
    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deleteUndo.failures.observe(this) { if (it > 0) deleteNotice.showFailures() }

        setLayout(R.layout.split_message_list)
        adaptivePanes = findViewById(R.id.container)
        adaptivePanes.folderRailEnabled = isDrawerEnabled && !isAdditionalMessageListDisplayed
        adaptivePanes.restoreWidths(savedInstanceState?.getFloatArray(STATE_PANE_WIDTHS))
        // The configuration predicts the first layout; measured window size decides subsequent presentations.
        split = AdaptiveMailPanes.usesSplit(this)
        adaptivePanes.onSplitChanged = { measuredSplit ->
            split = measuredSplit
            applyMeasuredPaneMode()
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

        val backPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                this@MessageHomeActivity.handleOnBackPressed(this)
            }
        }
        onBackPressedDispatcher.addCallback(this, backPressedCallback)
    }

    @Suppress("ReturnCount")
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        navigationDrawer?.close()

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
        ) as? LegacyMessageListFragment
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
            val messageListFragment = LegacyMessageListFragment.newInstance(
                search = search!!,
                isThreadDisplay = false,
                threadedList = generalSettingsManager.getConfig()
                    .display
                    .inboxSettings
                    .isThreadedViewEnabled,
                allowThreading = !noThreading,
            )
            fragmentTransaction.add(R.id.message_list_container, messageListFragment)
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
        val savedDisplayMode = savedInstanceState?.let {
            BundleCompat.getSerializable(it, STATE_DISPLAY_MODE, DisplayMode::class.java)
        }

        displayMode = resolveDisplayMode(
            savedMode = savedDisplayMode,
            isRestoring = savedInstanceState != null,
            hasMessageView = messageViewContainerFragment != null,
            hasMessageReference = messageReference != null,
            split = split,
        )
    }

    private fun initializeLayout() {
        progressBar = findViewById(R.id.message_list_progress)
    }

    private fun applyMeasuredPaneMode() {
        if (split == (displayMode == DisplayMode.SPLIT_VIEW) || messageListFragment == null ||
            isFinishing || isDestroyed || supportFragmentManager.isStateSaved ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) return
        routeMotion.finish()
        displayMode = resolveDisplayMode(
            savedMode = null,
            isRestoring = true,
            hasMessageView = messageViewContainerFragment != null,
            hasMessageReference = false,
            split = split,
        )
        displayViews(presentationOnly = true)
        messageViewContainerFragment?.onPanePresentationChanged()
    }

    private fun displayViews(presentationOnly: Boolean = false) {
        when (displayMode) {
            DisplayMode.MESSAGE_LIST -> {
                showMessageList(presentationOnly)
            }

            DisplayMode.MESSAGE_VIEW -> {
                showMessageView(presentationOnly)
            }

            DisplayMode.SPLIT_VIEW -> {
                val messageListFragment = checkNotNull(this.messageListFragment)

                messageListWasDisplayed = true
                val reader = messageViewContainerFragment
                if (!presentationOnly || !messageListFragment.isActive) {
                    messageListFragment.setFullyActive(restoreKeyboardFocus = !presentationOnly || reader == null)
                }
                adaptivePanes.showCompactReader = reader != null
                if (reader == null) {
                    showMessageViewPlaceHolder()
                } else if (!reader.isActive) {
                    reader.isActive = true
                }

                setDrawerLockState()
                showDefaultTitleView()
                if (presentationOnly) observeReaderWarmup() else onMessageListDisplayed()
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
            return false
        }

        val launchData = decodeExtrasToLaunchData(intent)
        val search = launchData.search

        // If no account has been specified, keep the currently active account when opening the Unified Folders
        val account = launchData.account
            ?: account?.takeIf { launchData.search.isUnified }
            ?: search.firstAccount()

        if (account == null) {
            if (isDrawerEnabled && accountManager.findAll().isEmpty()) launchAddAccountScreen()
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
                } else if (BuildConfig.FEATURE_DEBUG) {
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

        return LaunchData(createSearchAccount().relatedSearch)
    }

    private fun createDefaultLocalSearch(): LocalMessageSearch {
        val account = getDefaultAccountId()?.let { accountManager.findById(it) }
            ?: return createSearchAccount().relatedSearch
        return LocalMessageSearch().apply {
            addAccountId(account.id)
            addAllowedFolder(defaultFolderProvider.getDefaultFolder(account.id))
        }
    }

    private fun bindNativeHomeHostPalette() {
        val colors = nativeSemanticPalette()
        adaptivePanes.refreshDividerColors()
        findViewById<ProgressBar>(R.id.message_list_progress)?.bindMessageListProgress(colors)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        adaptivePanes.requestLayout()
        bindNativeHomeHostPalette()
    }

    public override fun onResume() {
        super.onResume()
        bindNativeHomeHostPalette()

        val currentConfig = MessageListActivityConfig.create(generalSettingsManager)
        val previousConfig = messageListActivityConfig
        messageListActivityConfig = currentConfig
        if (previousConfig != null && previousConfig != currentConfig) {
            recreate()
            return
        }

        if (displayMode != DisplayMode.MESSAGE_VIEW) {
            onMessageListDisplayed()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        applyMeasuredPaneMode()
        warmupResumed = true
        if (readerWarmup == ReaderWarmup.TRIMMED) readerWarmup = ReaderWarmup.PENDING
        if (readerWarmup == ReaderWarmup.PENDING) ReaderOpenQaTrace.markContext("provider-home-resumed")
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
        if (navigationDrawer?.isOpen == true) {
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
        super.onWindowFocusChanged(hasFocus)
        if (readerWarmup == ReaderWarmup.PENDING) {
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
        deleteNotice.show()

        if (contactRepository is CachingRepository) {
            (contactRepository as CachingRepository).clearCache()
        }
    }

    private fun currentWarmupList(): RecyclerView? =
        messageListFragment?.view?.findViewById<RecyclerView>(R.id.message_list)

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
        navigationDrawer?.isOpen == true -> blockedWarmup("provider-block-home-menu")
        !itemAnimationsIdle(list) -> blockedWarmup("provider-block-item-animation")
        else -> true
    }

    private var lastQaWarmupObstruction: String? = null

    private fun blockedWarmup(reason: String): Boolean {
        if (ReaderOpenQaTrace.isObserved && readerWarmup == ReaderWarmup.PENDING && reason != lastQaWarmupObstruction) {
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
        } else if (readerWarmup != ReaderWarmup.PENDING || !canWarmReader()) return
        if (warmupIdleQueued) return
        warmupIdleQueued = true
        lastQaWarmupObstruction = null
        if (owner == null && readerWarmup == ReaderWarmup.PENDING) ReaderOpenQaTrace.markContext("provider-idle-queued")
        Looper.myQueue().addIdleHandler(warmupIdle)
    }

    private fun runReaderWarmup() {
        if (readerWarmup != ReaderWarmup.PENDING) return
        readerWarmup = ReaderWarmup.DONE
        stopObservingReaderWarmup()
        readerBodyPool.warm()
        val current = search ?: return
        val inbox = current.unifiedFolderRole == FolderRole.INBOX || (singleFolderMode &&
            account?.inboxFolderId?.let { it == current.getFolderIdAtIndexOrNull(0) } == true)
        if (inbox && displayMode == DisplayMode.MESSAGE_LIST && !current.isManualSearch && isSearchViewCollapsed()) {
            currentWarmupList()?.let { list -> inboxThemes.start(this, list) { inboxLoaderFactory } }
        }
    }

    private fun stopObservingReaderWarmup() {
        lastQaWarmupObstruction = null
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
            inboxThemes.clear()
            // An already queued idle callback must not recreate a discarded spare.
            stopObservingReaderWarmup()
            readerWarmup = ReaderWarmup.TRIMMED
            ownedReaderPool?.trim()
            messageViewContainerFragment?.retireIdlePreviewOnOwnerLoss()
            messageListFragment?.retirePressedRenderer()
        }
    }

    override fun onStop() {
        deleteWindowGeneration++
        deleteNotice.detach()
        deleteUndo.hostStopped(isChangingConfigurations)
        ReaderHtmlCache.shared.retireSelectedWire()
        super.onStop()
        // A retained reader has a one-shot swipe warmup. Keep its working set on an in-app return.
        // System memory pressure still trims every pane, and an old configuration cannot reuse it.
        if (messageViewContainerFragment == null || isChangingConfigurations || isFinishing) {
            readerWarmup = ReaderWarmup.TRIMMED
            ownedReaderPool?.trim()
        }
    }

    override fun onDestroy() {
        adaptivePanes.onSplitChanged = null
        adaptivePanes.release()
        navigationDrawer?.close()
        stopObservingReaderWarmup()
        super.onDestroy()
        ownedReaderPool?.close()
    }

    public override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putFloatArray(STATE_PANE_WIDTHS, adaptivePanes.savedWidths())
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
        if (!isDrawerEnabled) return
        navigationDrawer = DropDownDrawer(
            parent = this,
            openAccount = { accountId -> openRealAccount(accountId) },
            openAddAccount = { launchAddAccountScreen() },
            openFolder = { accountId, folderId -> openFolder(accountId, folderId) },
            openUnifiedFolder = { role -> openUnifiedFolder(role) },
            openManageFolders = { accountId -> ManageFoldersActivity.launch(this, accountId) },
            toolbar = findViewById(R.id.toolbar),
            onChooserVisibilityChanged = { deleteNotice.setChooserVisible(it) },
        )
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

            if (folderId == account.autoExpandFolderId) {
                openFolder(accountId, folderId)
            } else {
                val search = LocalMessageSearch()
                search.addAllowedFolder(folderId)
                search.addAccountId(accountId)
                actionDisplaySearch(this, search, noThreading = false, newTask = false)
            }
        }
    }

    private fun performSearch(search: LocalMessageSearch) {
        initializeFromLocalSearch(search)

        val fragmentManager = supportFragmentManager

        check(!(BuildConfig.FEATURE_DEBUG && fragmentManager.backStackEntryCount > 0)) {
            "Don't call performSearch() while there are fragments on the back stack"
        }

        val openFolderTransaction = fragmentManager.beginTransaction().withRouteMotion()
        val messageListFragment = LegacyMessageListFragment.newInstance(
            search = search,
            isThreadDisplay = false,
            threadedList = generalSettingsManager.getConfig().display.inboxSettings.isThreadedViewEnabled,
            allowThreading = true,
        )
        openFolderTransaction.replace(R.id.message_list_container, messageListFragment)

        this.messageListFragment = messageListFragment
        openFolderTransaction.commit()
        messageListFragment.setFullyActive()
        onMessageListDisplayed()
    }

    protected open val isDrawerEnabled: Boolean = true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (navigationDrawer?.isOpen == true) return super.dispatchKeyEvent(event)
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
        } else if (displayMode == DisplayMode.SPLIT_VIEW && messageViewContainerFragment != null) {
            if (messageViewOnly) {
                finish()
            } else {
                val restoreFocus = messageViewContainerFragment?.view?.hasFocus() == true && !adaptivePanes.isInTouchMode
                if (restoreFocus) messageListFragment?.rememberReaderRowFocus()
                showMessageViewPlaceHolder()
                if (restoreFocus) messageListFragment?.onFullyActive()
            }
        } else if (isDrawerEnabled && currentAccount != null && supportFragmentManager.backStackEntryCount == 0) {
            if (currentSearch?.unifiedFolderRole != FolderRole.INBOX) {
                openUnifiedFolder(FolderRole.INBOX)
            } else {
                dispatchOnBackPressed(callback)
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
                    messageListFragment?.onFocusedAction(InboxSelection.Action.Flag)
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onToggleFlagged()
                }
                return true
            }

            'm' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment?.onFocusedAction(InboxSelection.Action.Move)
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onMove()
                }
                return true
            }

            'v' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment?.onFocusedAction(InboxSelection.Action.Archive)
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onArchive()
                }
                return true
            }

            'y' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment?.onFocusedAction(InboxSelection.Action.Copy)
                } else if (messageViewContainerFragment != null) {
                    messageViewContainerFragment!!.onCopy()
                }
                return true
            }

            'z' -> {
                if (displayMode == DisplayMode.MESSAGE_LIST) {
                    messageListFragment?.onFocusedAction(InboxSelection.Action.Read)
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
                        collapseSearchView()
                        messageListFragment?.finishActionMode()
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
        navigationDrawer?.isOpen != true

    override fun readerOwnsDocument(reference: MessageReference, item: MessageListItem, list: RecyclerView?): Boolean =
        messageViewContainerFragment?.ownsReaderDocument(reference) == true || inboxThemes.coversPress(reference, item, list)

    override fun listOwnsPressedDocument(reference: MessageReference): Boolean =
        messageListFragment?.ownsPressedDocument(reference) == true

    override fun openMessage(messageReference: MessageReference) = openMessage(messageReference, false)

    override fun openMessageAsPlainText(messageReference: MessageReference) = openMessage(messageReference, true)

    private fun openMessage(messageReference: MessageReference, readableOnly: Boolean) {
        val account = accountManager.findById(messageReference.accountId) ?: error("Account not found")
        val folderId = messageReference.folderId

        val draftsFolderId = account.draftsFolderId
        if (draftsFolderId != null && folderId == draftsFolderId) {
            // Drafts open Compose instead of installing a reader. Preserve a split or an existing reader.
            if (displayMode == DisplayMode.MESSAGE_VIEW && messageViewContainerFragment == null) {
                displayMode = DisplayMode.MESSAGE_LIST
            }
            MessageActions.actionEditDraft(this, messageReference)
        } else {
            val fragment = MessageViewContainerFragment.newInstance(
                reference = messageReference,
                isShowAccountIndicator = isShowAccountIndicator,
                readableOnly = readableOnly,
            )
            if (readableOnly) {
                messageListFragment?.retirePressedRenderer()
            } else {
                fragment.startSelectedMessageLoad(messageReference, messageListFragment?.takePressedDocument(messageReference),
                    inboxThemes.take(messageReference))
                messageListFragment?.transferPressedRenderer(messageReference, fragment)
            }
            // Supply the current mailbox before the pager installs its initial adapter.
            messageListFragment?.let { fragment.setViewModel(it.legacyViewModel) }
            // Unlike commit(), commitNow does not drain earlier transactions. A rapid open immediately
            // after split Back must win over the empty-reader transaction, even within the same event.
            if (placeholderEnqueued) supportFragmentManager.executePendingTransactions()
            supportFragmentManager.commitNow {
                replace(R.id.message_view_container, fragment, FRAGMENT_TAG_MESSAGE_VIEW_CONTAINER)
            }

            messageViewContainerFragment = fragment

            if (displayMode == DisplayMode.SPLIT_VIEW) {
                adaptivePanes.showCompactReader = true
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

        if (isDrawerEnabled && displayMode != DisplayMode.MESSAGE_VIEW) {
            setDrawerLockState()
        }

        if (displayMode == DisplayMode.SPLIT_VIEW) {
            showMessageViewPlaceHolder()
        }
    }

    private fun addMessageListFragment(fragment: LegacyMessageListFragment) {
        inboxThemes.clear()
        messageListFragment?.isActive = false

        supportFragmentManager.commit {
            withRouteMotion()
            replace(R.id.message_list_container, fragment)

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
        if (displayMode == DisplayMode.SPLIT_VIEW) showMessageViewPlaceHolder()

        val tmpSearch = LocalMessageSearch().apply {
            id = search?.id ?: accountId
            addAccountId(accountId)
            and(MessageSearchField.THREAD_ID, threadRootId.toString(), SearchAttribute.EQUALS)
        }

        initializeFromLocalSearch(tmpSearch)

        val fragment = LegacyMessageListFragment.newInstance(
            search = tmpSearch,
            isThreadDisplay = true,
            threadedList = false,
            allowThreading = false,
        )
        addMessageListFragment(fragment)
    }

    private fun showMessageViewPlaceHolder() {
        adaptivePanes.showCompactReader = false
        removeMessageViewContainerFragment()

        // Add placeholder fragment if necessary
        val fragmentManager = supportFragmentManager
        if (!placeholderEnqueued && fragmentManager.findFragmentByTag(FRAGMENT_TAG_PLACEHOLDER) == null) {
            placeholderEnqueued = true
            fragmentManager.commit {
                replace(R.id.message_view_container, PlaceholderFragment(), FRAGMENT_TAG_PLACEHOLDER)
                runOnCommit { placeholderEnqueued = false }
            }
        }

        messageListFragment!!.setActiveMessage(null)
    }

    internal fun ownsReaderPane(pane: MessageViewContainerFragment): Boolean = messageViewContainerFragment === pane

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
        fragmentTransaction.remove(messageListFragment!!)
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

    internal fun stageUiDeletion(rows: List<UiDeleteRow>, threaded: Boolean, beforeHide: () -> Unit = {}) {
        if (rows.isEmpty() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val selection = threaded to rows.toSet()
        if ((!threaded && deleteUndo.current?.entries?.any { selection.second.all(it.rows::contains) } == true) ||
            !preparingDeletions.add(selection)
        ) return
        val window = deleteWindowGeneration
        lifecycleScope.launch {
            var prepared: UiMessageDeletion? = null
            try {
                withContext(Dispatchers.IO) { prepared = messagingController.prepareUiDeletion(rows, threaded) }
                if (window != deleteWindowGeneration || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                beforeHide()
                deleteUndo.add(checkNotNull(prepared))
                prepared = null
                deleteNotice.show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (window == deleteWindowGeneration && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    deleteUndo.recordFailures(rows.distinct().size)
                }
            } finally {
                preparingDeletions.remove(selection)
                prepared?.abandon()
            }
        }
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

    private fun showMessageList(presentationOnly: Boolean = false) {
        messageViewOnly = false
        messageListWasDisplayed = true
        displayMode = DisplayMode.MESSAGE_LIST

        messageViewContainerFragment?.isActive = false
        val list = checkNotNull(messageListFragment)
        val activate = !presentationOnly || !list.isActive
        if (activate) list.isActive = true
        list.setActiveMessage(null)

        switchPane(reader = false, animate = !presentationOnly)
        removeMessageViewContainerFragment()
        if (activate) list.onFullyActive()

        setDrawerLockState()

        showDefaultTitleView()

        if (presentationOnly) observeReaderWarmup() else onMessageListDisplayed()
    }

    private fun setDrawerLockState() {
        if (!isDrawerEnabled) return

        if (isAdditionalMessageListDisplayed) {
            lockDrawer()
        } else {
            unlockDrawer()
        }
    }

    private fun showMessageView(presentationOnly: Boolean = false) {
        val messageViewContainerFragment = checkNotNull(this.messageViewContainerFragment)

        displayMode = DisplayMode.MESSAGE_VIEW
        stopObservingReaderWarmup()
        messageListFragment?.let { if (it.isActive) it.isActive = false }
        if (!messageViewContainerFragment.isActive) messageViewContainerFragment.isActive = true

        switchPane(reader = true, animate = !presentationOnly)

        if (isDrawerEnabled) {
            // Compact reader locks the toolbar, not the folder destination of a future wide window.
            lockDrawer(folderRailEligible = !isAdditionalMessageListDisplayed)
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

    private fun switchPane(reader: Boolean, animate: Boolean) {
        if (adaptivePanes.showCompactReader == reader) return
        routeMotion.finish()
        adaptivePanes.showCompactReader = reader
        if (animate && messageListWasDisplayed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            val target = findViewById<View>(if (reader) R.id.message_view_container else R.id.message_list_container)
            if (reader) {
                routeMotion.enterReader(target, target.layoutDirection)
            } else {
                routeMotion.enter(target, forward = false, layoutDirection = target.layoutDirection)
            }
        }
    }

    override fun onPause() {
        inboxThemes.clear()
        navigationDrawer?.close()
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

    private fun bindFolderRail(eligible: Boolean) {
        adaptivePanes.folderRailEnabled = eligible
        val drawer = navigationDrawer ?: return
        if (eligible && displayMode == DisplayMode.SPLIT_VIEW) {
            drawer.attachFolderRail(findViewById(R.id.adaptive_folder_rail))
        } else {
            drawer.detachFolderRail()
        }
    }

    private fun lockDrawer(folderRailEligible: Boolean = false) {
        bindFolderRail(folderRailEligible)
        navigationDrawer!!.lock()
        actionBar.setHomeAsUpIndicator(R.drawable.ic_arrow_back)
        actionBar.setHomeActionContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
    }

    private fun unlockDrawer() {
        bindFolderRail(true)
        navigationDrawer!!.unlock()
        actionBar.setHomeAsUpIndicator(R.drawable.ic_account_circle)
        actionBar.setHomeActionContentDescription(R.string.mcp_select_account)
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

    private fun LegacyMessageListFragment.setFullyActive(restoreKeyboardFocus: Boolean = true) {
        if (!isActive) isActive = true
        onFullyActive(restoreKeyboardFocus)
    }

    private fun configureDrawer() {
        val drawer = navigationDrawer ?: return
        val current = search ?: return
        val role = current.unifiedFolderRole
        when {
            role != null -> drawer.selectUnifiedFolder(role)
            current.isUnified -> drawer.selectAccount(UnifiedAccountId)
            singleFolderMode -> current.getFolderIdAtIndexOrNull(0)?.let { folderId ->
                drawer.selectFolder(current.getFirstAccountId(), folderId)
            }
            else -> account?.id?.let(drawer::selectAccount)
        }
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
         * Resolve presentation without reopening old launch intents on resize or restoration.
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
            split: Boolean = false,
        ): DisplayMode = when {
            split -> DisplayMode.SPLIT_VIEW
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

        private const val STATE_PANE_WIDTHS = "adaptivePaneWidths"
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
