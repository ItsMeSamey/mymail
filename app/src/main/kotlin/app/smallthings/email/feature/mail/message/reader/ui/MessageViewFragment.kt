package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messagelist.sameActionIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.performOutboxDeleteIfAvailable
import app.smallthings.email.legacy.ui.messagelist.showOutboxDeliveryActions
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.IntentSender.SendIntentException
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.WeakHashMap
import android.os.Parcelable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.FrameLayout
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.core.android.common.activity.CreateDocumentResultContract
import app.smallthings.email.android.R as DesignSystemR
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.ui.nativeui.inflateWithNativeTextColors
import com.eygraber.uri.toKmpUri
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.activity.MessageLoaderHelper.MessageLoaderCallbacks
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import app.smallthings.email.legacy.helper.HttpsUnsubscribeUri
import app.smallthings.email.legacy.helper.MailtoUnsubscribeUri
import app.smallthings.email.legacy.helper.UnsubscribeUri
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.provider.RawMessageProvider
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.message.reader.ui.DeliveryInput
import app.smallthings.email.feature.mail.message.reader.ui.DeliveryOutcome
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.feature.mail.message.reader.ui.ReaderCommand as Cmd
import app.smallthings.email.legacy.ui.helper.DisplayAddressHelper
import app.smallthings.email.legacy.ui.base.extensions.withArguments
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderResultContract
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsFragment
import app.smallthings.email.legacy.ui.messagesource.MessageSourceActivity
import app.smallthings.email.legacy.ui.messageview.MessageCryptoPresenter.MessageCryptoMvpView
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.share.ShareIntentBuilder
import java.util.Locale
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.mail.message.export.MessageFileNameSuggester
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract.Effect
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract.Event
import app.smallthings.email.feature.mail.message.reader.api.ui.bridge.MessageReaderBottomSheet
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.openintents.openpgp.util.OpenPgpIntentStarter
import app.smallthings.email.android.R as MessageReaderR

private const val TAG = "MessageViewFragment"

internal class ConfirmedLayoutRead(private val row: MessageListItem, private val generation: Long, val job: Job) {
    fun retainFor(next: MessageListItem?, currentGeneration: Long): ConfirmedLayoutRead? {
        if (!job.isActive) return null
        if (generation == currentGeneration && next != null && row.account === next.account &&
            row.sameActionIdentity(next, grouped = false) && !next.hasAttachments && !next.isMessageEncrypted &&
            !next.isInOutbox && next.folderId != next.account.draftsFolderId
        ) return this
        job.cancel()
        return null
    }
}

@Suppress("LargeClass", "TooManyFunctions")
class MessageViewFragment :
    Fragment(),
    ConfirmationDialogFragmentListener,
    AttachmentDisplayController,
    AttachmentViewCallback {

    private val themeManager: ThemeManager by inject()
    private val messageLoaderHelperFactory: MessageLoaderHelperFactory by inject()
    private val accountManager: LegacyAccountManager by inject()
    private val lastSelectedFolderStore: LastSelectedFolderStore by inject()
    private val messagingController: MessagingController by inject()
    private val outboxActionsController by lazy { MessagingControllerWrapper(messagingController) }
    private val attachmentLoadingController: AttachmentLoadingController by inject()
    private val shareIntentBuilder: ShareIntentBuilder by inject()
    private val generalSettingsManager: GeneralSettingsManager by inject()
    private val featureFlagProvider: FeatureFlagProvider by inject()
    private val appNameProvider: AppNameProvider by inject()
    private val messageReaderViewModel: MessageReaderViewContract.ViewModel<Part> by viewModel()
    private val messageReaderBottomSheet: MessageReaderBottomSheet by inject()
    private var readerDialog: Dialog? = null
    private var readToggleIcons: ReaderToggleIcons? = null
    private var mountedSenderHeading: View? = null
    private val logger: Logger by inject()
    private val replyAllStrategy: ReplyActionStrategy<LegacyAccount, Message> by inject()

    private val createDocumentLauncher: ActivityResultLauncher<CreateDocumentResultContract.Input> =
        registerForActivityResult(CreateDocumentResultContract()) { documentUri ->
            onDocumentDestinationResult(documentUri)
        }
    private val openDocumentTreeLauncher: ActivityResultLauncher<Uri?> =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { directoryUri ->
            onDocumentDestinationResult(directoryUri)
        }
    private val chooseFolderForCopyLauncher: ActivityResultLauncher<ChooseFolderResultContract.Input> =
        registerForActivityResult(ChooseFolderResultContract(ChooseFolderActivity.Action.COPY)) { result ->
            completeRefile(Cmd.Copy, picker = result)
        }
    private val chooseFolderForMoveLauncher: ActivityResultLauncher<ChooseFolderResultContract.Input> =
        registerForActivityResult(ChooseFolderResultContract(ChooseFolderActivity.Action.MOVE)) { result ->
            completeRefile(Cmd.Move, picker = result)
        }

    private lateinit var messageTopView: MessageTopView

    private var message: LocalMessage? = null
    // Delivery state: pending bit 0, failure bit 1, signed reason above them.
    private var remainder = 0L
    private var replacementHeader: LocalMessage? = null
    private lateinit var messageLoaderHelper: MessageLoaderHelper
    private lateinit var messageCryptoPresenter: MessageCryptoPresenter
    private var mMessageViewInfo: MessageViewInfo? = null
    private var mcpFormatRevision: String? = null
    private var pendingPlainTextBody: MessageViewInfo? = null
    private var preferredUnsubscribeUri: UnsubscribeUri? = null

    private val confirmedMessageExport: ConfirmedMessageExport by inject()

    private val fileNameSuggester: MessageFileNameSuggester by inject()

    private var pendingSpamConfirmation: Bundle? = null
    private var pendingDeleteConfirmation: UiDeleteRow? = null
    private lateinit var fragmentListener: MessageViewFragmentListener

    private lateinit var account: LegacyAccount
    lateinit var messageReference: MessageReference
    private var showAccountIndicator: Boolean = true

    private var pendingDocumentRequest: ReaderDocumentRequest? = null
    private val attachmentDownloads = Mutex()
    private var attachmentMetadataLoadFailed = false
    private var wasMessageMarkedAsOpened: Boolean = false

    private var isActive: Boolean = false

    private class AttachmentSheet(
        val owner: MessageViewInfo,
        val items: ImmutableList<AttachmentListItemModel>,
    )

    private val attachmentListBottomSheetState = MutableStateFlow<AttachmentSheet?>(null)
    private var visibleAttachmentSheet: AttachmentSheet? = null

    private val interactionSettings: InteractionSettings
        get() = generalSettingsManager.getConfig().interaction

    override fun onAttach(context: Context) {
        super.onAttach(context)

        fragmentListener = try {
            activity as MessageViewFragmentListener
        } catch (_: ClassCastException) {
            throw ClassCastException("This fragment must be attached to a MessageViewFragmentListener")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Hide the toolbar menu when first creating this fragment. The menu will be set to visible once this fragment
        // becomes the active page of the view pager in MessageViewContainerFragment.
        if (savedInstanceState == null) {
            setMenuVisibility(false)
        }

        messageReference = MessageReference.parse(arguments?.getString(ARG_REFERENCE))
            ?: error("Invalid argument '$ARG_REFERENCE'")

        showAccountIndicator = arguments?.getBoolean(ARG_SHOW_ACCOUNT_INDICATOR)
            ?: error("Missing argument: '$ARG_SHOW_ACCOUNT_INDICATOR'")

        if (savedInstanceState != null) {
            wasMessageMarkedAsOpened = savedInstanceState.getBoolean(STATE_WAS_MESSAGE_MARKED_AS_OPENED)
            isActive = savedInstanceState.getBoolean(STATE_IS_ACTIVE)
            pendingSpamConfirmation = savedInstanceState.getBundle(STATE_SPAM_CONFIRMATION)
            if (savedInstanceState.containsKey(STATE_DELETE_ROW_ID) && savedInstanceState.containsKey(STATE_DELETE_UID_VALIDITY)) {
                val ref = MessageReference.parse(savedInstanceState.getString(STATE_DELETE_REFERENCE))
                if (ref != null) pendingDeleteConfirmation = UiDeleteRow(
                    ref, savedInstanceState.getLong(STATE_DELETE_ROW_ID), savedInstanceState.getLong(STATE_DELETE_UID_VALIDITY),
                )
            }
            pendingDocumentRequest = savedInstanceState.getBundle(STATE_DOCUMENT_REQUEST)
                ?.let(ReaderDocumentRequest::fromBundle)
        }

        messageCryptoPresenter = MessageCryptoPresenter(messageCryptoMvpView)
        messageLoaderHelper = messageLoaderHelperFactory.createForMessageView(
            context = requireContext().applicationContext,
            loaderManager = loaderManager,
            fragmentManager = parentFragmentManager,
            callback = messageLoaderCallbacks,
        )

        setFragmentResultListener(MessageDetailsFragment.resultKey(messageReference), ::onMessageDetailsResult)
        // An already queued legacy result has no originating account, folder or UID.
        // A still-open Details sheet keeps its reference in its arguments and publishes on the scoped key.
        if (savedInstanceState != null) parentFragmentManager.clearFragmentResult(MessageDetailsFragment.LEGACY_RESULT_KEY)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val themedContext = ContextThemeWrapper(inflater.context, themeManager.appThemeResourceId)
        val layoutInflater = LayoutInflater.from(themedContext)

        val pager = parentFragment as? MessageViewContainerFragment
        val trace = pager?.traceFor(messageReference)
        val adjacentTrace = if (trace == null) pager?.traceForAdjacentInflation(messageReference) else null
        trace?.mark("selected-view-inflate-start")
        adjacentTrace?.mark("adjacent-view-inflate-start")
        val view = layoutInflater.inflateWithNativeTextColors(R.layout.message, container, false)
        trace?.mark("selected-view-inflate-complete")
        adjacentTrace?.mark("adjacent-view-inflate-complete")
        readToggleIcons = ReaderToggleIcons(requireContext())
        messageTopView = view.findViewById(R.id.message_view)
        if (trace != null && pager != null) {
            val selectedReference = messageReference
            messageTopView.traceFirstGeometry(trace, isActive = { pager.isActive }) {
                pager.messageReference == selectedReference && pager.traceFor(selectedReference) === trace
            }
        }

        initializeMessageTopView(messageTopView)

        return view
    }

    private val colorChoices by lazy(LazyThreadSafetyMode.NONE) {
        androidx.lifecycle.ViewModelProvider(requireActivity())[ReaderColorChoices::class.java]
    }
    private val colorMenuOwners = WeakHashMap<MenuItem, MessageContainerView>()
    // The current menu preparation or outstanding refresh. Older item bindings only authorize dispatch.
    private var preparedColorOwner: WeakReference<MessageContainerView>? = null
    private class AttachmentMenuAction(val menu: Menu, val item: MenuItem, val owner: MessageViewInfo)

    private var attachmentMenuAction: AttachmentMenuAction? = null
    private fun prepareColorMenu(menu: Menu) {
        val item = menu.findItem(R.id.toggle_message_colors) ?: return
        val body = messageTopView.colorMenuOwner()
        if (body != null && !colorMenuOwners.containsKey(item)) {
            colorMenuOwners[item] = body
            item.setOnMenuItemClickListener { changeMessageColors(it) }
        }
        item.isVisible = body != null && colorMenuOwners[item] === body
        val visibleOwner = body.takeIf { item.isVisible }
        if (preparedColorOwner?.get() !== visibleOwner) preparedColorOwner = visibleOwner?.let(::WeakReference)
        item.setTitle(if (body?.originalColors == true) R.string.reader_match_app_theme else R.string.reader_show_original_colors)
    }

    private fun changeMessageColors(item: MenuItem): Boolean {
        if (message == null || readerStart == StartPhase.Lookup) return false
        val body = colorMenuOwners[item] ?: return false
        if (body !== messageTopView.colorMenuOwner()) return false
        val original = !body.originalColors
        if (!body.changeColors(original)) return false
        colorChoices.setOriginal(messageReference, original)
        messageTopView.originalColors = original
        invalidateMenu()
        return true
    }

    private fun initializeMessageTopView(messageTopView: MessageTopView) {
        messageTopView.takeSelectedTheme = { info ->
            (parentFragment as? MessageViewContainerFragment)?.takeSelectedTheme(this, info, activity?.window?.decorView?.windowToken, account)
        }
        messageTopView.onHeaderAction = ::onHeaderAction
        messageTopView.setReaderHeaderActionOwner(message)
        messageTopView.setShowAccountIndicator(showAccountIndicator)
        messageTopView.onNativeLoadingFeedback = { passiveBody?.hideUntilSelected() }
        messageTopView.ownsRegisteredReaderPage = {
            (parentFragment as? MessageViewContainerFragment)?.ownsReaderAction(this) == true
        }
        messageTopView.isSelectedReader = {
            val pager = parentFragment as? MessageViewContainerFragment
            isActive && isResumed && pager != null && pager.isActive && pager.messageReference == messageReference
        }

        messageTopView.setAttachmentCallback(this)
        messageTopView.setMessageReaderViewModel(messageReaderViewModel)
        messageTopView.setMessageCryptoPresenter(messageCryptoPresenter)
        messageTopView.messageHeaderView.setUserActionsAllowed { message != null && messageTopView.isSelectedReader() }
        messageTopView.messageHeaderView.setActionGestureOwner {
            val generation = ReaderHtmlCache.shared.currentGeneration()
            val revision = actionRowRevision
            java.util.function.BooleanSupplier {
                generation == ReaderHtmlCache.shared.currentGeneration() && revision == actionRowRevision
            }
        }

        messageTopView.setMessageHeaderClickListener(messageHeaderClickListener)

        messageTopView.setOnDownloadButtonClickListener {
            onDownloadButtonClicked()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val parent = parentFragment as? MessageViewContainerFragment
        messageTopView.originalColors = colorChoices.usesOriginal(messageReference)
        messageTopView.readableOnly = parent?.opensAsPlainText(messageReference) == true
        if (messageTopView.readableOnly) messageTopView.renderPlainFormat = true
        parent?.traceFor(messageReference)?.mark("selected-view-created")
        refreshLoadingHeader(parent?.currentMessageList)
        prepareSwipeDocument()
        observeReaderSheets()
        completePendingDocument()

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    if (!isActive || readerStart == StartPhase.Lookup) return
                    menuInflater.inflate(R.menu.message_view_option_menu, menu)
                    addReaderCommands(menu)
                }

                override fun onPrepareMenu(menu: Menu) {
                    if (!isActive || readerStart == StartPhase.Lookup) return
                    prepareMenu(menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (!isActive || readerStart == StartPhase.Lookup || usesFullscreenReaderToolbar() && !messageTopView.isSelectedReader()) return false
                    return selectMenuItem(menuItem)
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )

        messageLoaderHelper.setIncludePlainText(messageTopView.renderPlainFormat)
        if (parent?.messageReference == messageReference) startReaderLoad()
    }

    private class PendingControl(private val view: View) {
        private val clickable = view.isClickable
        private val longClickable = view.isLongClickable
        private val focusable = view.isFocusable
        private val enabled = view.isEnabled
        private val accessibility = view.importantForAccessibility

        fun disable() {
            view.isClickable = false
            view.isLongClickable = false
            view.isFocusable = false
            if (view.id != R.id.subject) view.isEnabled = false
            if (view.id != R.id.subject) view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun restore(fullscreen: Boolean) {
            // Participant details move between the metadata row and the toolbar as the pane changes.
            val participantDetails = view.id == R.id.participants_container
            view.isEnabled = enabled
            view.isClickable = if (participantDetails) !fullscreen else clickable
            view.isLongClickable = longClickable
            view.isFocusable = if (participantDetails) !fullscreen else focusable
            view.importantForAccessibility = accessibility
        }
    }

    private var pendingControls = emptyList<PendingControl>()
    private var failedHeaderDatabaseId: Long? = null
    private var failedHeaderAccountObservation: Job? = null

    private fun disablePendingHeaderControls(header: View) {
        if (pendingControls.isEmpty()) {
            pendingControls = listOf(R.id.subject, R.id.participants_container)
                .map { PendingControl(header.findViewById(it)) }
        }
        pendingControls.forEach { it.disable() }
    }

    private val dateFormatter: RelativeDateTimeFormatter by inject()
    private var pendingRow: MessageListItem? = null
    private var pendingEnvelopePartId: Long? = null
    private var pendingEnvelopeHasBody: Boolean? = null
    private var pendingEnvelopeGeneration = -1L

    internal fun idleEnvelopeHasBody(row: MessageListItem): Boolean? =
        pendingEnvelopeHasBody.takeIf { pendingRow === row && pendingEnvelopeGeneration == ReaderHtmlCache.shared.currentGeneration() }
    private var pendingImagePolicy: PreparedReaderImagePolicy? = null
    private var envelopeJob: Job? = null
    private val localStores: LocalStoreProvider by inject()

    internal fun refreshLoadingHeader(info: MessageListInfo?) {
        val root = view ?: return
        noteActionRow(info)
        revalidatePendingImagePolicy()
        failedHeaderDatabaseId?.let { databaseId ->
            if (info == null) return
            val row = info.messageListItems.getOrNull(info.readerMailbox.positionOf(messageReference))
            if (row != null && row.databaseId == databaseId && row.messageReference == messageReference &&
                row.account === account
            ) return
            retireFailedReaderHeader()
        }
        if (message != null || attachmentMetadataLoadFailed) return
        val header = info?.loadingHeader(messageReference)
        val cells = root.findViewById<app.smallthings.email.legacy.view.MessageHeader>(R.id.header_container)
        if (header == null) {
            retireSwipeDocument()
            retirePendingEnvelope()
            retirePendingImagePolicy()
            clearSenderHeading()
            cells.visibility = View.GONE
            messageTopView.presentPendingBody()
            return
        }
        val list = checkNotNull(info)
        val row = list.messageListItems[list.readerMailbox.positionOf(messageReference)]
        val previous = pendingRow
        if (row === previous) return
        val waiting = swipeMountSource
        val retryHeld = previous != null && previous.messageReference == row.messageReference &&
            previous.account === row.account && previous.databaseId == row.databaseId &&
            (swipeRequest?.let { !it.declined && it.matches(previous, ReaderHtmlCache.shared.currentGeneration()) } == true ||
                waiting?.let { it.reference == messageReference && it.databaseId == row.databaseId &&
                    it.generation == ReaderHtmlCache.shared.currentGeneration() } == true)
        if (previous != null) retireSwipeDocument()
        retirePendingEnvelope(nextRow = row)
        retirePendingImagePolicy()
        val subject = header.subject.takeUnless { it.isNullOrEmpty() } ?: getString(R.string.general_no_subject)
        val fullscreen = usesFullscreenReaderToolbar()
        // Sent, draft and outbox list labels describe recipients. The reader always identifies the author.
        val recipientLabel = DisplayAddressHelper.shouldShowRecipients(row.account, row.folderId, row.isInOutbox)
        cells.bindIndexedSender(row.fromAddress, header.correspondent.takeUnless { recipientLabel },
            messageTopView.isSelectedReader(), fullscreen)
        // An indexed row carries a correspondent, while real recipients come from its bounded envelope.
        cells.clearRecipientNames()
        cells.bindAccountIndicator(row.account, showAccountIndicator)
        if (row.account.isOpenPgpProviderConfigured()) cells.setCryptoStatusLoading() else cells.hideCryptoStatus()
        disablePendingHeaderControls(cells)
        cells.findViewById<TextView>(R.id.date).apply {
            if (row.messageDate > 0L) {
                val date = dateFormatter.formatDate(row.messageDate, MessageListDateTimeFormat.Contextual)
                if (!date.contentEquals(text)) text = date
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        cells.findViewById<TextView>(R.id.subject).apply {
            if (!subject.contentEquals(text)) text = subject
        }
        cells.findViewById<TextView>(R.id.from).apply {
            visibility = if (fullscreen || text.isBlank()) View.GONE else View.VISIBLE
        }
        cells.visibility = View.VISIBLE
        if (fullscreen && messageTopView.isSelectedReader()) bindSenderHeading()
        messageTopView.presentPendingBody()

        // The selected local loader already supplies this envelope. An offscreen page may bind a bounded
        // copy read from the existing store, but never becomes an owner of the message or command menu.
        val container = parentFragment as? MessageViewContainerFragment ?: return
        if (!container.isActive || container.messageReference == messageReference ||
            container.messageReference.accountId != messageReference.accountId ||
            container.messageReference.folderId != messageReference.folderId || readerStartRequested) return
        pendingRow = row
        val reference = messageReference
        val generation = ReaderHtmlCache.shared.currentGeneration()
        if (retryHeld && container.isSwipeTarget(reference)) prepareSwipeDocument()
        envelopeJob = viewLifecycleOwner.lifecycleScope.launch {
            val envelope = withContext(Dispatchers.IO) {
                try {
                    localStores.existingInstance(reference.accountId)?.getFolder(reference.folderId)
                        ?.getReaderNeighborEnvelope(reference.uid, row.databaseId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } ?: return@launch
            if (!viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                view !== root || message != null || attachmentMetadataLoadFailed || pendingRow !== row ||
                !container.isActive || container.messageReference.accountId != reference.accountId ||
                container.messageReference.folderId != reference.folderId ||
                ReaderHtmlCache.shared.currentGeneration() != generation ||
                accountManager.tryGetLoadedAccount(reference.accountId) !== row.account) return@launch
            messageTopView.setHeaders(envelope, row.account, envelope.folder.type != FolderType.OUTBOX)
            pendingEnvelopePartId = envelope.messagePartId
            pendingEnvelopeHasBody = envelope.isSet(Flag.X_DOWNLOADED_FULL) &&
                !envelope.isSet(Flag.X_DOWNLOADED_PARTIAL) && !envelope.isSet(Flag.DELETED)
            pendingEnvelopeGeneration = generation
            container.bindPreparedImagePolicy(reference, this@MessageViewFragment)
            container.requestIdleNextPreview()
        }
    }

    internal fun bindPendingImagePolicy(policy: PreparedReaderImagePolicy) {
        val row = pendingRow ?: return
        val parent = parentFragment as? MessageViewContainerFragment ?: return
        if (view == null || message != null || readerLoadStarted || attachmentMetadataLoadFailed ||
            !parent.isActive || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            row.messageReference != policy.reference || policy.reference != messageReference ||
            row.databaseId != policy.databaseId || pendingEnvelopePartId != policy.messagePartId ||
            neighborFactory.currentPressedAccount(policy) !== row.account) return

        pendingImagePolicy = policy
        messageTopView.presentPendingImageConsent(policy.hasExternalImages, policy.showPictures)
    }

    private fun ownsSelectedImagePolicy(policy: PreparedReaderImagePolicy): Boolean {
        val issuingRow = pendingRow
        return (issuingRow == null || issuingRow.account === account) &&
            neighborFactory.currentPressedAccount(policy) === account
    }

    internal fun revalidatePendingImagePolicy() {
        val policy = pendingImagePolicy ?: return
        val current = if (readerLoadStarted) {
            ownsSelectedImagePolicy(policy)
        } else {
            val row = pendingRow
            row != null && neighborFactory.currentPressedAccount(policy) === row.account
        }
        if (!current) retirePendingImagePolicy()
    }

    internal fun retirePendingImagePolicy() {
        if (pendingImagePolicy == null) return
        pendingImagePolicy = null
        messageTopView.retirePendingImageConsent()
    }

    private class IdleNext(
        val row: MessageListItem, val generation: Long, val slot: FrameLayout, val viewport: View,
        val width: Int, val height: Int, val root: View, val pool: ReaderBodyPool,
    ) {
        val epoch = pool.pressEpoch
        val left = slot.left
        val top = slot.top
        var queued: android.os.MessageQueue.IdleHandler? = null
        var job: Job? = null
        var body: SwipeDocumentPresentation? = null
        var policy: PreparedReaderImagePolicy? = null
        var html: String? = null
        var bodyStamp: ReaderBodyStamp? = null
        var held = false
    }

    private var idleNext: IdleNext? = null

    private var claimedIdleBody: SwipeDocumentPresentation? = null
    private var heldViewportTraversal: HeldViewportTraversal? = null

    private enum class Wake { Stop, Draw, Bounds, Visibility }

    /** One registration per held page; a detached observer may still be dispatching a snapshot. */
    private inner class HeldViewportTraversal(
        val target: View, var bounds: View?, val owned: (() -> Boolean)?, val visible: (() -> Boolean)?,
        val action: () -> Unit,
    ) : View.OnAttachStateChangeListener {
        private var frame: android.view.ViewTreeObserver.OnPreDrawListener? = null
        private var natural: android.view.ViewTreeObserver.OnPreDrawListener? = null
        private val active get() = frame ?: natural
        private var observer: android.view.ViewTreeObserver? = null
        private val resized = View.OnLayoutChangeListener { _, l, t, r, b, x, y, u, v ->
            if (bounds != null && (l != x || t != y || r != u || b != v)) {
                stopResizing()
                if (target.isAttachedToWindow) onViewAttachedToWindow(target)
            }
        }

        private fun stopResizing() {
            bounds?.removeOnLayoutChangeListener(resized)
            target.removeOnLayoutChangeListener(resized)
            bounds = null
        }

        fun start() {
            bounds?.let { it.addOnLayoutChangeListener(resized); target.addOnLayoutChangeListener(resized) }
            target.addOnAttachStateChangeListener(this)
            if (target.isAttachedToWindow) onViewAttachedToWindow(target)
        }

        override fun onViewAttachedToWindow(v: View) {
            if (heldViewportTraversal !== this || active != null || bounds != null) return
            if (owned?.invoke() == false) return cancel()
            val tree = target.viewTreeObserver
            lateinit var listener: android.view.ViewTreeObserver.OnPreDrawListener
            listener = android.view.ViewTreeObserver.OnPreDrawListener {
                if (active === listener && target.isAttachedToWindow) {
                    val current = owned?.invoke() != false
                    if ((!current || visible?.invoke() != false) && active === listener) {
                        cancel()
                        if (current) action()
                    }
                }
                true
            }
            observer = tree
            if (visible == null) frame = listener else natural = listener
            tree.addOnPreDrawListener(listener)
            if (visible == null) target.postInvalidateOnAnimation()
        }

        override fun onViewDetachedFromWindow(v: View) {
            active?.let { listener -> observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener) }
            natural = null
            frame = null
            observer = null
        }

        fun cancel() {
            if (heldViewportTraversal !== this) return
            heldViewportTraversal = null
            stopResizing()
            target.removeOnAttachStateChangeListener(this)
            onViewDetachedFromWindow(target)
        }
    }

    private fun cancelHeldViewportTraversal() { heldViewportTraversal?.cancel() }

    private fun awaitHeldViewport(
        view: View, bounds: View? = null, owned: (() -> Boolean)? = null, visible: (() -> Boolean)? = null,
        action: () -> Unit,
    ) {
        if (heldViewportTraversal != null) return
        val registration = HeldViewportTraversal(view, bounds, owned, visible, action)
        heldViewportTraversal = registration
        registration.start()
    }

    internal fun cancelClaimedIdlePreview() {
        if (claimedIdleBody != null && claimedIdleBody === passiveBody) retireSwipeDocument()
    }

    internal fun hasSubmittedIdleNext(): Boolean {
        val work = idleNext ?: return false
        if (work.body == null || !work.ownsLeaseEpoch()) return false
        work.held = true
        return true
    }

    internal fun cancelIdleNextPreview() {
        val work = idleNext ?: return
        idleNext = null
        work.queued?.let { android.os.Looper.myQueue().removeIdleHandler(it) }
        work.job?.cancel()
        work.body?.release()
    }

    private fun IdleNext.ownsLeaseEpoch() =
        view === root && pool.pressEpoch == epoch && ReaderBodyPool.from(root.context) === pool

    private fun IdleNext.ownsPage(): Boolean = ownsLeaseEpoch() && pendingRow === row &&
        !readerStartRequested && !attachmentMetadataLoadFailed &&
        !messageTopView.renderPlainFormat && row.messageReference == messageReference &&
        view?.findViewById<FrameLayout>(R.id.reader_body_slot) === slot && slot.isAttachedToWindow &&
        viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        ReaderHtmlCache.shared.currentGeneration() == generation

    private fun readyViewport(root: View, slot: View, viewport: View) =
        root.isLaidOut && !root.isLayoutRequested && slot.isLaidOut && !slot.isLayoutRequested &&
            viewport.isLaidOut && !viewport.isLayoutRequested && viewport.scrollY == 0 &&
            slot.width > 0 && viewport.height > slot.top

    private fun sameBounds(slot: View, viewport: View, rect: android.graphics.Rect) =
        slot.left == rect.left && slot.top == rect.top && slot.right == rect.right && viewport.height == rect.bottom

    private fun IdleNext.matchesPage(): Boolean = ownsPage() && slot.isLaidOut && !slot.isLayoutRequested &&
        viewport.isLaidOut && !viewport.isLayoutRequested && viewport.scrollY == 0 &&
        left == slot.left && top == slot.top && width == slot.width && height == viewport.height - slot.top

    internal fun hasIdlePreviewLayout(): Boolean {
        val root = view ?: return false
        val slot = root.findViewById<FrameLayout>(R.id.reader_body_slot) ?: return false
        val viewport = root.findViewById<View>(R.id.message_scrollview) ?: return false
        return readyViewport(root, slot, viewport)
    }

    internal fun startIdleNextPreview(onDecline: () -> Unit = {}, ownerEligible: (Boolean) -> Boolean): Boolean {
        val root = view ?: return false
        val row = pendingRow ?: return false
        if (idleNext != null || swipeRequest != null || passiveBody != null || !row.isEligibleForReaderSwipeSpare()) return false
        val slot = root.findViewById<FrameLayout>(R.id.reader_body_slot)
        val pool = ReaderBodyPool.from(root.context) ?: return false
        // The scroll viewport ends above compact actions and the download remainder.
        // Its unpadded content column places the body slot directly below the header.
        val viewport = root.findViewById<View>(R.id.message_scrollview)
        val work = IdleNext(row, ReaderHtmlCache.shared.currentGeneration(), slot, viewport,
            slot.width, viewport.height - slot.top, root, pool)
        if (!pool.hasReady || work.width <= 0 || work.height <= 0 || !work.matchesPage()) return false
        idleNext = work
        fun current() = idleNext === work && ownerEligible(work.held) && work.matchesPage()
        fun decline() {
            if (idleNext !== work) return
            cancelIdleNextPreview()
            onDecline()
        }
        fun idle(action: () -> Unit) {
            work.queued = android.os.MessageQueue.IdleHandler {
                work.queued = null
                if (current() && pool.hasReady) action() else decline()
                false
            }.also { android.os.Looper.myQueue().addIdleHandler(it) }
        }
        idle {
            work.job = viewLifecycleOwner.lifecycleScope.launch {
                val doc = loadCurrentSwipeDocument(::current) {
                    neighborFactory.neighborDocument(messageReference, row.databaseId, work.generation)
                }
                val policy = doc?.imagePolicy
                if (doc == null || policy == null || !current()) {
                    decline()
                    return@launch
                }
                idle present@{
                    if (neighborFactory.currentPressedAccount(policy) !== row.account) {
                        decline()
                        return@present
                    }
                    val renderer = pool.acquireReady(slot.context) ?: run { decline(); return@present }
                    if (!current()) {
                        pool.release(renderer)
                        decline()
                        return@present
                    }
                    val body = SwipeDocumentPresentation(pool, renderer, slot, messageTopView.originalColors,
                        (parentFragment as? MessageViewContainerFragment)?.neighborProjection(messageReference, doc.html))
                    // Checkout and projection can call back before there is a body for cancellation to release.
                    if (neighborFactory.currentPressedAccount(policy) !== row.account || !current()) {
                        pool.release(renderer)
                        decline()
                        return@present
                    }
                    work.body = body
                    work.policy = policy
                    work.html = doc.html
                    work.bodyStamp = doc.bodyStamp
                    val submitted = try {
                        body.bindPreview(doc.html, readerConfig, work.height, {
                            (idleNext === work && work.ownsPage()) || (claimedIdleBody === body && passiveBody === body && work.ownsPage() &&
                                (parentFragment as? MessageViewContainerFragment)?.isSwipeTarget(messageReference) == true)
                        })
                    } catch (_: RuntimeException) {
                        false
                    }
                    if (!submitted) {
                        if (claimedIdleBody === body && passiveBody === body) retireSwipeDocument() else decline()
                    }
                }
            }
        }
        return true
    }

    internal fun claimIdleNextPreview(reference: MessageReference, mayReveal: (() -> Boolean)?): Boolean {
        val work = idleNext ?: return false
        val body = work.body ?: return false
        val policy = work.policy ?: return false
        val parent = parentFragment as? MessageViewContainerFragment ?: return false
        if (reference != messageReference || (mayReveal != null && !parent.isSwipeTarget(reference)) || !work.ownsPage() ||
            neighborFactory.currentPressedAccount(policy) !== work.row.account) return false
        idleNext = null
        if (mayReveal != null) swipeRequest = SwipeDocumentRequest(work.row, work.generation)
        passiveOwner = PassiveOwner(work.row, work.generation, policy.messagePartId, policy, work.bodyStamp)
        passiveBody = body
        claimedIdleBody = body
        if (mayReveal != null) {
            // A claimed forecast bypasses the direct held load that normally publishes its policy.
            parent.publishPreparedImagePolicy(policy)
            if (claimedIdleBody !== body || passiveBody !== body || !work.ownsPage()) {
                if (claimedIdleBody === body && passiveBody === body) retireSwipeDocument()
                return false
            }
            val root = checkNotNull(view)
            val slot = work.slot
            val viewport = work.viewport
            recoverHeldViewport(body, root, slot, viewport, checkNotNull(work.html),
                android.graphics.Rect(work.left, work.top, work.left + work.width, work.top + work.height),
                predicted = true, mayReveal = mayReveal,
            ) {
                parent.isSwipeTarget(reference) && work.ownsPage() && neighborFactory.currentPressedAccount(policy) === work.row.account
            }
        }
        return true
    }

    private fun recoverHeldViewport(
        body: SwipeDocumentPresentation,
        root: View,
        slot: FrameLayout,
        viewport: View,
        html: String,
        initialBounds: android.graphics.Rect,
        predicted: Boolean,
        mayReveal: () -> Boolean,
        ownsSource: () -> Boolean,
    ) {
        var staged = body
        var bounds = initialBounds
        var attempts = 0
        fun ownsHeld() = passiveBody === staged && (!predicted || claimedIdleBody === staged) && ownsSource()
        fun shown() = root.isShown && slot.isShown
        fun layoutReady() = shown() && mayReveal() && readyViewport(root, slot, viewport)
        fun waitForLayout() {
            if (!ownsHeld()) return
            val wake = Wake.entries[ReaderPresentation.wake(attempts, slot.width > 0 && viewport.height > slot.top, shown())]
            if (wake == Wake.Stop) return
            awaitHeldViewport(slot, viewport.takeIf { wake == Wake.Bounds },
                if (wake == Wake.Draw) null else ::ownsHeld,
                if (wake == Wake.Visibility) ::layoutReady else null,
            ) {
                attempts = if (wake == Wake.Draw) attempts + 1 else 1
                if (!ownsHeld()) return@awaitHeldViewport
                if (!layoutReady()) return@awaitHeldViewport waitForLayout()
                if (!sameBounds(slot, viewport, bounds)) {
                    // Reuse the same lease; a resized document always needs a new commit and fence.
                    val pool = ReaderBodyPool.from(root.context) ?: return@awaitHeldViewport
                    val renderer = staged.takeForSelected(pool) ?: return@awaitHeldViewport
                    if (!ownsHeld()) {
                        pool.release(renderer)
                        if (passiveBody === staged) retireSwipeDocument()
                        return@awaitHeldViewport
                    }
                    bounds = android.graphics.Rect(slot.left, slot.top, slot.right, viewport.height)
                    staged = SwipeDocumentPresentation(pool, renderer, slot, messageTopView.originalColors)
                    passiveBody = staged
                    if (predicted) claimedIdleBody = staged
                    val submitted = try {
                        staged.bindPreview(html, readerConfig, bounds.height(), ::ownsHeld)
                    } catch (_: RuntimeException) {
                        false
                    }
                    if (!submitted) {
                        if (passiveBody === staged) retireSwipeDocument()
                        return@awaitHeldViewport
                    }
                }
                if (!ownsHeld()) return@awaitHeldViewport
                val requested = staged
                val rect = bounds
                requested.watchRevealedViewport(viewport, rect) {
                    if (passiveBody === requested) recoverHeldViewport(requested, root, slot, viewport, html, rect,
                        predicted, mayReveal, ownsSource)
                }
                requested.revealAfterFreshFence(
                    { staged === requested && ownsHeld() && layoutReady() && sameBounds(slot, viewport, rect) },
                    ::waitForLayout,
                )
            }
        }
        waitForLayout()
    }

    private var swipeJob: Job? = null
    private var swipeRequest: SwipeDocumentRequest? = null
    private var passiveBody: SwipeDocumentPresentation? = null
    private data class PassiveOwner(
        val row: MessageListItem,
        val generation: Long,
        val messagePartId: Long,
        val imagePolicy: PreparedReaderImagePolicy?,
        val bodyStamp: ReaderBodyStamp?,
    )
    private var passiveOwner: PassiveOwner? = null
    private val readerConfig: WebViewConfigProvider by inject()
    private val neighborFactory: MessageLoaderHelperFactory by inject()

    private var emptyWindowPresented = false
    internal var bodyPresented = false
        private set
    private var drawnGeneration = -1L
    private var drawnRow: MessageListItem? = null

    internal fun ownsDrawnNeighbor(row: MessageListItem, generation: Long): Boolean {
        val local = message ?: return false
        return view != null && bodyPresented && readerLoadStarted && drawnGeneration == generation &&
            drawnRow === row && messageReference == row.messageReference && row.account === account &&
            local.databaseId == row.databaseId && local.messagePartId > 0 && mMessageViewInfo?.message === local &&
            mMessageViewInfo?.isMessageIncomplete == false
    }

    internal fun hasReadySnapFrame(row: MessageListItem, generation: Long): Boolean {
        if (ownsDrawnNeighbor(row, generation)) return true
        val owner = passiveOwner ?: return false
        return owner.row === row && owner.generation == generation && passiveBody?.hasRevealedFrame() == true
    }

    internal val holdsSwipeRenderer: Boolean get() = passiveBody != null

    internal fun ownsSwipeReference(reference: MessageReference?) = reference == messageReference

    private var cancelSwipeMountRetry: (() -> Unit)? = null
    private var swipeMountSource: ReaderPagePreparation.Source? = null
    private fun awaitSwipeMount(root: View, source: ReaderPagePreparation.Source, retry: () -> Unit) {
        if (swipeMountSource == source) return
        cancelSwipeMountRetry?.invoke()
        val lifecycle = viewLifecycleOwner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) return

        fun retryWhenReady() {
            if (swipeMountSource != source || root.height <= 0 ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            cancelSwipeMountRetry?.invoke()
            retry()
        }
        val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> retryWhenReady() }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> retryWhenReady()
                Lifecycle.Event.ON_DESTROY -> cancelSwipeMountRetry?.invoke()
                else -> Unit
            }
        }
        swipeMountSource = source
        cancelSwipeMountRetry = {
            swipeMountSource = null
            cancelSwipeMountRetry = null
            root.removeOnLayoutChangeListener(layout)
            lifecycle.removeObserver(observer)
        }
        root.addOnLayoutChangeListener(layout)
        lifecycle.addObserver(observer)
    }

    private var confirmedLayoutRead: ConfirmedLayoutRead? = null

    internal fun prepareConfirmedLayout() {
        val row = pendingRow ?: return
        val pane = view ?: return
        val container = parentFragment as? MessageViewContainerFragment ?: return
        val ref = messageReference
        val cache = ReaderHtmlCache.shared
        val generation = cache.currentGeneration()
        confirmedLayoutRead = confirmedLayoutRead?.retainFor(row, generation)
        if (!pane.hasWindowFocus() || readerLoadStarted || row.hasAttachments || row.isMessageEncrypted || row.isInOutbox ||
            row.folderId == row.account.draftsFolderId || hasReadySnapFrame(row, generation) ||
            confirmedLayoutRead != null || attachmentMetadataLoadFailed || messageTopView.renderPlainFormat) return
        val job = viewLifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val (html, root) = neighborFactory.confirmedLayoutSource(ref, row.databaseId, row.account, generation) ?: return@launch
                val slot = pane.findViewById<View>(R.id.reader_body_slot) ?: return@launch
                if (readerLoadStarted || pendingRow == null || confirmedLayoutRead?.job !== coroutineContext[Job] ||
                    !container.isSwipeTarget(ref) || view !== pane ||
                    !slot.isAttachedToWindow || !slot.isLaidOut || !pane.isLaidOut || pane.isLayoutRequested ||
                    slot.isLayoutRequested || slot.width <= 0 || cache.currentGeneration() != generation) return@launch
                val cfg = readerConfig.current()
                val owner = ReaderHtmlCache.ProjectionOwner(cache.currentProjectionEpoch(), ref.accountId.toString(),
                    ref.folderId, row.databaseId, ref.uid, root, cfg.textZoom, cfg.autoFitWidth)
                app.smallthings.email.legacy.view.ConfirmedForegroundWire.capture(
                    slot, owner, html, generation, cfg.useDarkMode, messageTopView.originalColors,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unavailable optional source leaves the ordinary selected reader in control.
            } finally {
                if (confirmedLayoutRead?.job === coroutineContext[Job]) confirmedLayoutRead = null
            }
        }
        confirmedLayoutRead = ConfirmedLayoutRead(row, generation, job)
        job.start()
    }

    internal fun prepareSwipeDocument(): Boolean {
        val container = parentFragment as? MessageViewContainerFragment ?: return false
        val root = view ?: return false
        val row = pendingRow ?: return false
        val reference = messageReference
        if (!container.isSwipeTarget(reference) || readerStartRequested || row.isMessageEncrypted ||
            row.hasAttachments || messageTopView.renderPlainFormat) return false
        val generation = ReaderHtmlCache.shared.currentGeneration()
        swipeRequest?.let { request ->
            if (request.matches(row, generation)) return !request.declined
            retireSwipeDocument()
        }
        if (row.isInOutbox || row.folderId == row.account.draftsFolderId) return false
        val pool = ReaderBodyPool.from(root.context) ?: return false
        val poolEpoch = pool.pressEpoch
        fun rowIsCurrent() = !readerStartRequested && view === root && pendingRow === row && container.isSwipeTarget(reference) &&
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            !attachmentMetadataLoadFailed && ReaderHtmlCache.shared.currentGeneration() == generation &&
            pool.pressEpoch == poolEpoch && ReaderBodyPool.from(root.context) === pool
        val source = ReaderPagePreparation.Source(reference, row.databaseId, generation)
        if (root.height <= 0 || !viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            awaitSwipeMount(root, source) {
                if (rowIsCurrent() && messageReference == reference && parentFragment === container) prepareSwipeDocument()
            }
            return false
        }
        cancelSwipeMountRetry?.invoke()
        val slot = root.findViewById<FrameLayout>(R.id.reader_body_slot)
        if (!rowIsCurrent() || root.height <= 0) return false
        if (!pool.canPrepareSwipe) return false

        val request = SwipeDocumentRequest(row, generation)
        swipeRequest = request
        fun current() = swipeRequest === request && rowIsCurrent()
        fun decline() {
            if (swipeRequest !== request) return
            val wasCurrent = current()
            swipeJob = null
            retireSwipeDocument()
            request.onFailureIfCurrent(wasCurrent) {
                swipeRequest = request
                container.prepareSwipeDocumentFallback(source, this@MessageViewFragment)
            }
        }

        val job = viewLifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val document = loadCurrentSwipeDocument(::current) {
                neighborFactory.neighborDocument(reference, row.databaseId, generation)
            }
            fun validPolicy(policy: PreparedReaderImagePolicy) = neighborFactory.currentPressedAccount(policy) === row.account
            if (document == null || document.imagePolicy?.let(::validPolicy) == false) {
                decline()
                return@launch
            }
            val viewport = root.findViewById<View>(R.id.message_scrollview)
            fun ownsSource() = document.imagePolicy?.let(::validPolicy) != false && current()
            fun layoutReady() = viewport != null && readyViewport(root, slot, viewport)
            fun mount() {
                if (!ownsSource() || !layoutReady() || viewport == null) {
                    decline()
                    return
                }
                val bounds = android.graphics.Rect(slot.left, slot.top, slot.right, viewport.height)
                if (!current()) return decline()
                if (document.bodyStamp != null && document.imagePolicy?.hasExternalImages == false) {
                    // Only the measured, verified local source is eligible to allocate a second renderer.
                    pool.warmMeasured(document.html.length)
                }
                if (!current()) return decline()
                document.imagePolicy?.let(container::publishPreparedImagePolicy)
                if (!current()) return decline()
                val renderer = pool.acquireReady(slot.context) ?: return decline()
                if (!current()) {
                    pool.release(renderer)
                    return decline()
                }
                val body = SwipeDocumentPresentation(pool, renderer, slot, messageTopView.originalColors,
                    container.neighborProjection(reference, document.html))
                if (!ownsSource()) {
                    pool.release(renderer)
                    return decline()
                }
                passiveBody = body
                passiveOwner = PassiveOwner(row, generation, document.messagePartId, document.imagePolicy, document.bodyStamp)
                try {
                    fun recover() {
                        recoverHeldViewport(body, root, slot, viewport, document.html, bounds,
                            predicted = false, mayReveal = { true }, ownsSource = ::ownsSource)
                    }
                    body.watchRevealedViewport(viewport, bounds, ::recover)
                    val submitted = body.bindPreview(document.html, readerConfig, bounds.height(), ::ownsSource, {
                        layoutReady() && root.isShown && slot.isShown && sameBounds(slot, viewport, bounds)
                    }, ::recover)
                    if (!submitted && passiveBody === body) decline()
                } catch (_: RuntimeException) {
                    if (passiveBody === body) decline()
                }
            }
            if (layoutReady()) {
                mount()
            } else {
                // Envelope binding or a footer update may have a traversal outstanding. No lease is checked out yet.
                awaitHeldViewport(root, action = ::mount)
            }
        }
        swipeJob = job
        container.prioritizeSwipeRenderer(source)
        if (!job.start()) retireSwipeDocument()
        return swipeRequest === request && !request.declined
    }

    private fun takeSelectedRenderer(
        info: MessageViewInfo, pool: ReaderBodyPool, context: Context,
    ): app.smallthings.email.legacy.view.NativeMessageBodyView? {
        val owner = passiveOwner ?: return null
        val local = info.message as? LocalMessage ?: return null
        val reference = messageReference
        fun ownsSelection() = messageReference == reference && message === local && local.accountId == reference.accountId &&
            local.folder.databaseId == reference.folderId && local.uid == reference.uid &&
            local.databaseId == owner.row.databaseId &&
            ReaderPagerWire.reuse(owner.messagePartId, local.messagePartId, info.isMessageIncomplete, info.cryptoResultAnnotation != null) &&
            owner.bodyStamp != null && owner.bodyStamp == local.readerBodyStamp &&
            ReaderHtmlCache.shared.currentGeneration() == owner.generation && messageTopView.isSelectedReader() &&
            !messageTopView.renderPlainFormat
        if (!ownsSelection() || !info.attachments.isNullOrEmpty()) return null
        // Optional reuse must not wait behind an account write. Selected content still binds normally.
        if (accountManager.tryGetLoadedAccount(reference.accountId) !== owner.row.account) return null

        val preview = passiveBody ?: return null
        val selectedRenderer = preview.takeForSelected(pool) ?: return null
        passiveBody = null
        retireSwipeDocument()
        val adopted = pool.adoptReady(context, selectedRenderer)
        return adopted ?: run {
            pool.release(selectedRenderer)
            null
        }
    }

    internal fun retireConfirmedLayoutRead() {
        confirmedLayoutRead?.job?.cancel()
        confirmedLayoutRead = null
    }

    internal fun retireSwipeDocument() {
        cancelIdleNextPreview()
        claimedIdleBody = null
        cancelHeldViewportTraversal()
        cancelSwipeMountRetry?.invoke()
        swipeJob?.cancel()
        swipeJob = null
        swipeRequest = null
        passiveOwner = null
        val retired = passiveBody
        passiveBody = null
        retired?.release()
        if (view != null && passiveBody == null) messageTopView.restorePendingBodyCover()
    }

    private fun retirePendingEnvelope() = retirePendingEnvelope(null)

    private fun retirePendingEnvelope(nextRow: MessageListItem?) {
        confirmedLayoutRead = confirmedLayoutRead?.retainFor(nextRow, ReaderHtmlCache.shared.currentGeneration())
        envelopeJob?.cancel()
        envelopeJob = null
        pendingRow = null
        if (pendingEnvelopePartId != null) messageTopView.clearHeaderContactNames()
        pendingEnvelopePartId = null
        pendingEnvelopeHasBody = null
    }

    private fun hideLoadingHeader() {
        if (view != null) messageTopView.retirePendingBody()
    }

    private fun observeReaderSheets() {
        val anchor = messageTopView
        val sizeFormatter = SizeFormatter(resources)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    messageReaderViewModel.effect.collect { effect ->
                        when (effect) {
                            Effect.TriggerOnReplyAllListener -> onReplyAll()
                            Effect.TriggerOnReplyListener -> onReply(forceReplyAction = true)
                        }
                    }
                }
                launch {
                    try {
                        combine(
                            attachmentListBottomSheetState,
                            messageReaderViewModel.state.map {
                                it.showReaderActionsBottomSheet to it.messageReaderActions
                            }.distinctUntilChanged(),
                        ) { attachments, readerActions -> attachments to readerActions }
                            .distinctUntilChanged()
                            .collect { (sheet, readerActions) ->
                                dismissReaderDialog()
                                var currentDialog: Dialog? = null
                                fun accepts(part: AttachmentViewInfo): Boolean = sheet != null &&
                                    admitsAttachmentSheet(sheet, currentDialog) && sheet.items.any { it.attachment === part }
                                currentDialog = when {
                                    sheet != null && isCurrentAttachmentSheet(sheet) -> AttachmentListModalBottomSheet(
                                        anchor = anchor,
                                        attachments = sheet.items,
                                        sizeFormatter = sizeFormatter,
                                        onDismissRequest = {
                                            if (admitsAttachmentSheet(sheet, currentDialog)) retireAttachmentSheet()
                                        },
                                        onAttachmentClick = { attachment ->
                                            if (accepts(attachment)) {
                                                retireAttachmentSheet()
                                                onViewAttachment(attachment)
                                            }
                                        },
                                        onSaveClick = { attachment ->
                                            if (accepts(attachment)) {
                                                onSaveAttachment(attachment)
                                            }
                                        },
                                        onSaveAllClick = {
                                            if (admitsAttachmentSheet(sheet, currentDialog)) onSaveAllAttachments()
                                        },
                                    ).also { visibleAttachmentSheet = sheet }
                                    readerActions.first -> messageReaderBottomSheet.show(
                                        anchor = anchor,
                                        actions = readerActions.second,
                                        onClick = { action ->
                                            messageReaderViewModel.event(Event.OnMessageReaderBottomSheetActionClick(action))
                                        },
                                        onDismiss = {
                                            if (readerDialog === currentDialog) {
                                                messageReaderViewModel.event(Event.CloseMessageReaderBottomSheet())
                                            }
                                        },
                                    )
                                    else -> null
                                }
                                readerDialog = currentDialog
                            }
                    } finally {
                        dismissReaderDialog()
                    }
                }
            }
        }
    }

    private fun dismissReaderDialog() {
        val dialog = readerDialog
        readerDialog = null
        visibleAttachmentSheet = null
        dialog?.dismiss()
    }

    private fun isCurrentAttachmentSheet(sheet: AttachmentSheet): Boolean =
        attachmentListBottomSheetState.value === sheet && mMessageViewInfo === sheet.owner &&
            messageTopView.isSelectedReader() && messageTopView.hasDisplayedMessageBody()

    private fun admitsAttachmentSheet(sheet: AttachmentSheet, dialog: Dialog?): Boolean =
        dialog != null && readerDialog === dialog && visibleAttachmentSheet === sheet && isCurrentAttachmentSheet(sheet)

    private fun retireAttachmentSheet() {
        attachmentListBottomSheetState.value = null
        if (visibleAttachmentSheet != null) dismissReaderDialog()
    }

    private fun retireAttachmentPresentation() {
        retireAttachmentMenu()
        retireAttachmentSheet()
    }

    private var actionLeaseState = 0
    private var actionRowRevision = 0L
    private var freshActionHeader: LocalMessage? = null

    private fun noteActionRow(list: MessageListInfo?) {
        val bound = message ?: return
        if (list == null || !::account.isInitialized) return
        val row = list.messageListItems.getOrNull(list.readerMailbox.positionOf(messageReference))
        val stillListed = row != null && row.databaseId == bound.databaseId && row.messageReference == messageReference &&
            hasSameReaderAccount(account, row.account)
        val receipt = NativeMessageCapability.actionObservation(actionLeaseState, stillListed)
        actionLeaseState = receipt and 7
        if (receipt and 8 != 0) {
            actionRowRevision++
            freshActionHeader = null
        }
    }

    private fun dispatchReaderAction(action: () -> Unit) {
        val bound = message ?: return
        val root = view ?: return
        val pane = parentFragment as? MessageViewContainerFragment ?: return
        val ref = messageReference
        val epoch = pane.stableReaderActionEpoch(this) ?: return
        if (bound.makeMessageReference() != ref || bound.isSet(Flag.DELETED)) return
        val list = pane.currentMessageList
        noteActionRow(list)
        val row = list?.messageListItems?.getOrNull(list.readerMailbox.positionOf(ref))
        if (NativeMessageCapability.actionLease(actionLeaseState, row != null) and 1 == 0) return
        if (row != null && (row.databaseId != bound.databaseId || !hasSameReaderAccount(account, row.account))) return

        val current = accountManager.tryGetLoadedAccount(ref.accountId)
        if (current != null && !hasSameReaderAccount(account, current)) return
        // The normal indexed case needs no disk read or thread handoff.
        val retained = NativeMessageCapability.actionLease(actionLeaseState, row != null) and 2 != 0
        if (current != null && !retained) {
            action()
            return
        }

        val revision = actionRowRevision
        val databaseId = bound.databaseId
        val partId = bound.messagePartId
        val evidence = NativeMessageCapability.actionEvidence(retained, mMessageViewInfo?.rootPart == null, partId <= 0)
        val token = root.windowToken
        val boundAccount = account
        viewLifecycleOwner.lifecycleScope.launch {
            var retry = 0
            while (view === root && root.windowToken === token && message === bound && pane.stableReaderActionEpoch(this@MessageViewFragment) == epoch &&
                actionRowRevision == revision) {
                val valid = withContext(Dispatchers.IO) {
                    try {
                        if (!hasSameReaderAccount(boundAccount, accountManager.findById(ref.accountId))) false
                        else if (evidence == 0) true
                        else {
                            val folder = localStores.existingInstance(ref.accountId)?.getFolder(ref.folderId)
                            when {
                                folder == null -> false
                                evidence == 1 -> folder.hasReaderActionHeader(ref.uid, databaseId)
                                else -> folder.hasReaderActionSource(ref.uid, databaseId, partId)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!valid || view !== root || root.windowToken !== token || message !== bound ||
                    pane.stableReaderActionEpoch(this@MessageViewFragment) != epoch || actionRowRevision != revision) return@launch
                val updated = pane.currentMessageList
                val item = updated?.messageListItems?.getOrNull(updated.readerMailbox.positionOf(ref))
                val receipt = NativeMessageCapability.actionLease(actionLeaseState, item != null)
                if (retained != (receipt and 2 != 0) || receipt and 1 == 0) return@launch
                if (item != null && (item.databaseId != databaseId ||
                        !hasSameReaderAccount(boundAccount, item.account))) return@launch
                val published = accountManager.tryGetLoadedAccount(ref.accountId)
                if (published != null) {
                    if (hasSameReaderAccount(boundAccount, published)) action()
                    return@launch
                }
                val tick = NativeMessageCapability.actionRetry(retry)
                kotlinx.coroutines.delay((tick and 255).toLong())
                retry = tick ushr 8
            }
        }
    }

    private fun bindDecodedMessageInfo(info: MessageViewInfo?) {
        if (mMessageViewInfo === info) return
        mMessageViewInfo = info
        retireAttachmentPresentation()
    }

    override fun onStart() {
        super.onStart()
        (parentFragment as? MessageViewContainerFragment)?.let { parent ->
            refreshLoadingHeader(parent.currentMessageList)
            prepareSwipeDocument()
        }
    }

    override fun onStop() {
        cancelPendingReaderStart()
        (parentFragment as? MessageViewContainerFragment)?.retireSwipeDocumentFallback(messageReference, this)
        retireSwipeDocument()
        retirePendingEnvelope()
        retirePendingImagePolicy()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        retireReaderActionMenu()
        retirePendingImagePolicy()
    }

    override fun onDestroyView() {
        mcpFormatRevision = null
        cancelPendingReaderStart()
        if (::messageTopView.isInitialized) {
            messageTopView.clearFirstGeometryTrace()
            messageTopView.onHeaderAction = null
            messageTopView.setReaderHeaderActionOwner(null)
        }
        retireReaderActionMenu()
        colorMenuOwners.clear()
        preparedColorOwner = null
        retireAttachmentPresentation()
        (parentFragment as? MessageViewContainerFragment)?.retireSwipeDocumentFallback(messageReference, this)
        retireSwipeDocument()
        retirePendingEnvelope()
        retirePendingImagePolicy()
        retireFailedReaderHeader()
        pendingControls = emptyList()
        clearSenderHeading()
        readToggleIcons = null
        dismissReaderDialog()
        startPhase(StartInput.Reset)
        remainder = 0L
        replacementHeader = null
        bodyPresented = false
        drawnRow = null
        emptyWindowPresented = false
        messageTopView.retirePendingBody()
        messageTopView.onNativeLoadingFeedback = null
        messageTopView.onDocumentReadyForDraw = null
        messageTopView.onDocumentLoadFailed = null
        messageTopView.onEmptyWindowFrame = null
        messageTopView.onDocumentInvalidated = null
        messageTopView.onBodyDrawn = null
        messageTopView.clearHeaderContactNames()
        messageTopView.releaseMessageContent()
        pendingPlainTextBody = null
        bindDecodedMessageInfo(null)
        attachmentMetadataLoadFailed = false
        super.onDestroyView()
    }

    private var readerQaTrace: ReaderOpenQaTrace.Trace? = null

    // reader_session::loader selected-startup wire. A Job is a platform
    // handle, not a second source of truth for the selected phase.
    private enum class StartPhase { Idle, Lookup, Unavailable, Attached }
    private enum class StartInput { Probe, Complete, Abandon, Retry, Reset }
    private enum class StartEffect { Ignore, Find, Attach, ShowFailure, StartAgain, RetryLoader }
    private var readerStart = StartPhase.Idle
    private var readerAccountJob: Job? = null
    internal val readerLoadStarted get() = readerStart == StartPhase.Attached
    private val readerStartRequested get() = readerStart != StartPhase.Idle

    private fun startPhase(input: StartInput, found: Boolean = false): StartEffect {
        val plan = NativeMessageCapability.selectedStart(readerStart.ordinal, input.ordinal, found)
        readerStart = StartPhase.entries[plan and 3]
        return StartEffect.entries[plan ushr 2]
    }

    internal fun cancelPendingReaderStart() {
        val job = readerAccountJob ?: return
        readerAccountJob = null
        startPhase(StartInput.Abandon)
        job.cancel()
    }

    private fun startReaderLoad() {
        val ownerView = view ?: return
        if (readerStartRequested) return
        cancelSwipeMountRetry?.invoke()
        cancelHeldViewportTraversal()
        passiveBody?.stopWatchingViewport()
        val parent = parentFragment as? MessageViewContainerFragment
        val trace = parent?.traceFor(messageReference)
        trace?.mark("selected-loader-start")
        messageTopView.onDocumentReadyForDraw = ::retireSwipeDocument
        messageTopView.onDocumentLoadFailed = { failed ->
            if (view === ownerView && mMessageViewInfo === failed && messageTopView.isSelectedReader()) {
                showReaderLoadFailure(R.string.status_loading_error, failed.message as? LocalMessage, coverRetry = true)
            }
        }
        messageTopView.onDocumentInvalidated = {
            if (bodyPresented) parent?.interruptIdleNextPreview(keepSubmitted = false)
            bodyPresented = false
            emptyWindowPresented = false
        }
        messageTopView.onEmptyWindowFrame = { info ->
            if (info.emptyBodyEvidence != ReaderEmptyBody.VISIBLE_PLAIN_TEXT) {
                if (!emptyWindowPresented && isResumed && isActive) parent?.prepareNextInFolder(messageReference)
                emptyWindowPresented = true
            }
        }
        messageTopView.onBodyDrawn = {
            emptyWindowPresented = false
            bodyPresented = true
            drawnGeneration = ReaderHtmlCache.shared.currentGeneration()
            drawnRow = parent?.currentReaderRow(messageReference)
            val colorOwner = messageTopView.colorMenuOwner()
            if (isActive && colorOwner != null && preparedColorOwner?.get() !== colorOwner) {
                preparedColorOwner = WeakReference(colorOwner)
                invalidateMenu()
            }
            if (isResumed && isActive) parent?.prepareNextInFolder(messageReference)
        }
        trace?.mark("selected-account-start")
        val reference = messageReference
        val cached = accountManager.tryGetLoadedAccount(reference.accountId)
        when (startPhase(StartInput.Probe, cached != null)) {
            StartEffect.Attach -> return startReaderWithAccount(checkNotNull(cached), parent, trace)
            StartEffect.Find -> Unit
            else -> return
        }
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val loaded = withContext(Dispatchers.IO) { accountManager.findById(reference.accountId) }
                if (readerAccountJob !== coroutineContext[Job] || view !== ownerView ||
                    messageReference != reference || parentFragment !== parent ||
                    (parent != null && parent.messageReference != reference)) return@launch
                readerAccountJob = null
                when (startPhase(StartInput.Complete, loaded != null)) {
                    StartEffect.ShowFailure -> showReaderLoadFailure(R.string.status_loading_error)
                    StartEffect.Attach -> startReaderWithAccount(checkNotNull(loaded), parent, trace)
                    else -> Unit
                }
            } finally {
                if (readerAccountJob === coroutineContext[Job]) {
                    readerAccountJob = null
                    startPhase(StartInput.Abandon)
                }
            }
        }
        readerAccountJob = job
        job.start()
    }

    private fun startReaderWithAccount(
        current: LegacyAccount, parent: MessageViewContainerFragment?, trace: ReaderOpenQaTrace.Trace?,
    ) {
        account = current
        retireConfirmedLayoutRead()
        trace?.mark("selected-account-complete")

        readerQaTrace = trace
        messageTopView.readerQaTrace = readerQaTrace
        messageTopView.beginLoadingFeedback()
        trace?.mark("selected-loader-attachment-start")
        messageLoaderHelper.startSelectedReader(
            messageReference, account, parent?.takeInitialRead(messageReference), readerQaTrace,
        )
        trace?.mark("selected-loader-attachment-complete")

        invalidateMenu()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_WAS_MESSAGE_MARKED_AS_OPENED, wasMessageMarkedAsOpened)
        outState.putBoolean(STATE_IS_ACTIVE, isActive)
        outState.putBundle(STATE_SPAM_CONFIRMATION, pendingSpamConfirmation)
        pendingDeleteConfirmation?.let {
            outState.putString(STATE_DELETE_REFERENCE, it.reference.toIdentityString())
            outState.putLong(STATE_DELETE_ROW_ID, it.databaseId)
            outState.putLong(STATE_DELETE_UID_VALIDITY, it.uidValidity)
        }
        outState.putBundle(STATE_DOCUMENT_REQUEST, pendingDocumentRequest?.toBundle())
    }

    override fun setMenuVisibility(menuVisible: Boolean) {
        isActive = menuVisible

        super.setMenuVisibility(menuVisible)

        if (menuVisible) {
            onReaderSelected()
            messageLoaderHelper.resumeCryptoOperationIfNecessary()
        } else {
            retireReaderActionMenu()
            mcpFormatRevision = null
            // When the menu is hidden, the message associated with this fragment is no longer active. If the user
            // returns to it, we want to mark the message as opened again.
            cancelPendingReaderStart()
            wasMessageMarkedAsOpened = false
            retireFailedReaderHeader()
            retireAttachmentPresentation()
            clearSenderHeading()
            if (::messageTopView.isInitialized) messageTopView.pauseReaderPresentation()
        }
    }

    override fun onResume() {
        super.onResume()
        onReaderSelected()
        messageCryptoPresenter.onResume()
    }

    override fun onPause() {
        retireReaderActionMenu()
        mcpFormatRevision = null
        retireAttachmentPresentation()
        clearSenderHeading()
        if (::messageTopView.isInitialized) messageTopView.pauseReaderPresentation()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()

        if (requireActivity().isChangingConfigurations) {
            messageLoaderHelper.onDestroyChangingConfigurations()
        } else {
            messageLoaderHelper.onDestroy()
        }
    }

    private fun usesFullscreenReaderToolbar() =
        (activity as? MessageHomeActivity)?.usesFullscreenReaderToolbar() == true

    internal fun onPanePresentationChanged() {
        retireReaderActionMenu()
        bindSenderHeading()
    }

    private fun bindSenderHeading() {
        if (view == null) return
        val fullscreen = usesFullscreenReaderToolbar()
        messageTopView.messageHeaderView.setSenderInToolbar(fullscreen)
        // Moving participant details inline must not make a loading or failed envelope actionable.
        pendingControls.forEach { it.disable() }
        messageTopView.setAttachmentSummaryInHeader(!fullscreen)
        if (!fullscreen) retireAttachmentMenu()
        val provisional = message == null
        if (!fullscreen || !messageTopView.isSelectedReader() ||
            provisional && view?.findViewById<View>(R.id.header_container)?.visibility != View.VISIBLE) {
            clearSenderHeading()
            return
        }
        val heading = messageTopView.messageHeaderView.senderHeading()
        heading.isClickable = !provisional
        heading.isFocusable = !provisional
        activity?.findViewById<NativeMailToolbar>(R.id.toolbar)?.setHeadingView(heading)
        mountedSenderHeading = heading
    }

    private fun clearSenderHeading() {
        val heading = mountedSenderHeading ?: return
        activity?.findViewById<NativeMailToolbar>(R.id.toolbar)?.clearHeadingView(heading)
        mountedSenderHeading = null
    }

    private fun addReaderCommands(menu: Menu) {
        for (entry in NativeReaderMenu.overflowEntries(requireContext())) {
            menu.add(Menu.NONE, entry.id, Menu.NONE, entry.label).apply {
                setIcon(entry.icon)
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }
        }
        if (usesFullscreenReaderToolbar()) {
            menu.findItem(R.id.toggle_unread).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
    }

    private inline fun currentRefileActions(
        spamFolder: () -> Long? = { account.spamFolderId },
    ) = NativeMessageCapability.forReader(
        loaded = message != null,
        outbox = isOutbox,
        supportsMove = { messagingController.isMoveCapable(account.id) },
        supportsCopy = { messagingController.isCopyCapable(account.id) },
        archiveFolder = { account.archiveFolderId },
        spamFolder = spamFolder,
        currentFolder = { messageReference.folderId },
    )

    private fun prepareMenu(menu: Menu) {
        val bound = message
        val actions = NativeMessageCapability.actionMenu(bound != null, bound != null && isOutbox)
        val canMark = actions and 2 != 0
        menu.findItem(R.id.delete).apply {
            isVisible = true
            isEnabled = actions and 1 != 0
        }
        menu.findItem(R.id.reader_toggle_star).apply {
            isVisible = canMark
            val starred = bound?.isSet(Flag.FLAGGED) == true
            setTitle(if (starred) R.string.unflag_action else R.string.flag_action)
            setIcon(if (starred) R.drawable.ic_star_filled else R.drawable.ic_star)
        }
        menu.findItem(R.id.toggle_unread).apply {
            isVisible = canMark
            if (canMark) {
                val read = bound?.isSet(Flag.SEEN) == true
                setTitle(if (read) R.string.mark_as_unread_action else R.string.mark_as_read_action)
                icon = readToggleIcons?.forMessage(read)
            }
        }
        currentRefileActions().bindTo(menu)
        prepareColorMenu(menu)
        prepareAttachmentMenu(menu)
        menu.findItem(R.id.set_format_plain).isVisible = !isRenderPlainFormat()
        menu.findItem(R.id.set_format_html).isVisible = isRenderPlainFormat()

        menu.findItem(R.id.move_to_drafts).apply {
            isVisible = isOutbox
            setTitle(R.string.outbox_delivery_title)
        }
        menu.findItem(R.id.unsubscribe).isVisible = preferredUnsubscribeUri != null
        menu.findItem(R.id.show_headers).isVisible = true
        menu.findItem(R.id.export_eml).isVisible =
            featureFlagProvider.provide(GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML).isEnabled()
        menu.findItem(R.id.print)?.isVisible = true
        menu.findItem(R.id.edit_as_new_message)?.isVisible = message != null
        menu.findItem(R.id.share)?.isVisible = message != null
    }

    private fun retireAttachmentMenu() {
        val action = attachmentMenuAction ?: return
        attachmentMenuAction = null
        if (action.menu.findItem(action.item.itemId) === action.item) {
            action.menu.removeItem(action.item.itemId)
        }
    }

    private fun prepareAttachmentMenu(menu: Menu) {
        val owner = mMessageViewInfo
        if (owner == null || !usesFullscreenReaderToolbar() || !messageTopView.isSelectedReader() ||
            !messageTopView.hasDisplayedMessageBody()) {
            retireAttachmentMenu()
            return
        }
        val count = owner.visibleAttachments { _, _, _ -> }
        val old = attachmentMenuAction
        if (count > 0 && old?.owner === owner && old.menu === menu &&
            menu.findItem(old.item.itemId) === old.item) return

        retireAttachmentMenu()
        if (count == 0) return
        // A retained popup may still dispatch a captured ID after this menu publishes a new owner.
        val id = View.generateViewId()
        val title = resources.getQuantityString(R.plurals.message_view_attachments_menu_count, count, count)
        val item = menu.add(Menu.NONE, id, Menu.NONE, title).apply {
            setIcon(DesignSystemR.drawable.ic_attachment)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        }
        val action = AttachmentMenuAction(menu, item, owner)
        attachmentMenuAction = action
        item.setOnMenuItemClickListener {
            attachmentMenuAction === action && menu.findItem(id) === item &&
                usesFullscreenReaderToolbar() && mMessageViewInfo === owner && showAttachmentListBottomSheet()
        }
    }

    private var readerActionMenu: NativeReaderMenu? = null
    private var readerMenuGeneration = 0L

    private fun ownsHeaderAction(owner: LocalMessage, anchor: View): Boolean =
        messageTopView.isSelectedReader() && message === owner && anchor.isAttachedToWindow && anchor.isShown && anchor.isEnabled && anchor.windowToken === view?.windowToken

    private fun onHeaderAction(owner: LocalMessage, anchor: View) {
        val pane = parentFragment as? MessageViewContainerFragment ?: return
        val epoch = pane.stableReaderActionEpoch(this) ?: return
        if (!ownsHeaderAction(owner, anchor)) return
        val token = anchor.windowToken ?: return
        val revision = actionRowRevision
        val generation = withdrawReaderMenu()
        fun current() = generation == readerMenuGeneration && revision == actionRowRevision &&
            anchor.windowToken === token && parentFragment === pane &&
            pane.stableReaderActionEpoch(this) == epoch && ownsHeaderAction(owner, anchor)
        fun plan() = NativeReaderMenu.plan(anchor.id) { messageTopView.messageHeaderView.readerReplyActions() }

        if (!current()) return // Closing the previous native window may reenter Mail.
        val popup = NativeReaderMenu.choose(anchor, requireContext(), plan()) { action ->
            if (current() && NativeReaderMenu.admits(plan(), action)) {
                ++readerMenuGeneration // Consume either a direct action or a popup selection once.
                readerActionMenu = null
                runReaderMessageAction(action)
            }
        } ?: return
        if (current()) {
            readerActionMenu = popup
            popup.show()
        } else {
            popup.close()
        }
    }

    internal fun retireReaderActionMenu() { withdrawReaderMenu() }

    private fun withdrawReaderMenu(): Long {
        val generation = ++readerMenuGeneration
        val old = readerActionMenu
        readerActionMenu = null
        old?.close()
        return generation
    }

    private fun runReaderMessageAction(action: Int) {
        when (action) {
            R.id.reply -> onReply(forceReplyAction = true)
            R.id.reply_all -> onReplyAll()
            R.id.forward -> onForward()
            R.id.forward_as_attachment -> onForwardAsAttachment()
        }
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private fun selectMenuItem(item: MenuItem): Boolean {
        if (message == null) return false

        when (item.itemId) {
            R.id.reader_toggle_star -> onToggleFlagged()
            R.id.delete -> onDelete()
            R.id.edit_as_new_message -> onEditAsNewMessage()
            R.id.share -> onSendAlternate()
            R.id.toggle_unread -> onToggleRead()
            R.id.refile_archive -> onArchive()
            R.id.refile_spam -> onSpam()
            R.id.refile_move -> onMove()
            R.id.refile_copy -> onCopy()
            R.id.move_to_drafts -> onMoveToDrafts()
            R.id.unsubscribe -> onUnsubscribe()
            R.id.show_headers -> onShowHeaders()
            R.id.print -> {
                printMessage()
                return true
            }

            R.id.export_eml -> if (
                featureFlagProvider.provide(GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML).isEnabled()
            ) {
                onExportEml()
            } else {
                return true
            }

            R.id.toggle_message_colors -> return changeMessageColors(item)
            R.id.set_format_plain -> onDisplayPlainText()
            R.id.set_format_html -> onDisplayHTML()
            else -> return false
        }

        return true
    }

    private fun printMessage() {
        val messageViewInfo = mMessageViewInfo ?: return
        MessagePrinter(
            context = requireContext(),
            appName = appNameProvider.appName,
            noSubjectText = getString(R.string.general_no_subject),
        ).print(messageViewInfo, messageTopView.allowsRemoteImagesForPrint(messageViewInfo))
    }

    private fun onShowHeaders() {
        val launchIntent = MessageSourceActivity.createLaunchIntent(requireActivity(), messageReference)
        startActivity(launchIntent)
    }

    private fun showMessage(
        messageViewInfo: MessageViewInfo,
    ) {
        readerQaTrace?.mark("reader-hide-ime-start")
        hideKeyboard()
        readerQaTrace?.mark("reader-hide-ime-complete")

        val handledByCryptoPresenter = messageCryptoPresenter.maybeHandleShowMessage(
            messageTopView,
            account,
            messageViewInfo,
        )

        val selectedContainer = (parentFragment as? MessageViewContainerFragment)
            ?.takeIf { messageTopView.isSelectedReader() && it.pressedRenderer?.reference == messageReference }
        if (handledByCryptoPresenter) {
            retireSwipeDocument()
            selectedContainer?.releasePressedRenderer()
        }
        if (!handledByCryptoPresenter) {
            messageTopView.setAttachmentSummaryInHeader(!usesFullscreenReaderToolbar())
            val press = selectedContainer?.pressedRenderer
            if (press != null) {
                try {
                    messageTopView.showMessage(account, messageViewInfo, earlyOwner = press) { pool, context ->
                        press.takeSelected(
                            pool,
                            context,
                            messageViewInfo,
                            selected = { view != null && message === messageViewInfo.message &&
                                messageReference == press.reference && messageTopView.isSelectedReader() },
                            finalParent = messageTopView.preparedParent(press),
                            currentAccount = neighborFactory::currentPressedAccount,
                        ).also { if (it == null) selectedContainer.releasePressedRenderer(press) }
                    }
                } finally {
                    selectedContainer.releasePressedRenderer(press)
                }
            } else if (passiveBody == null) {
                val pager = parentFragment as? MessageViewContainerFragment
                val ready = if (message === messageViewInfo.message && !messageTopView.renderPlainFormat && !messageTopView.readableOnly) {
                    pager?.selectedNeighborProjection(this, messageViewInfo, account)
                } else null
                messageTopView.showMessage(account, messageViewInfo, readyNeighbor = ready, selectedRenderer = null)
            } else {
                messageTopView.showMessage(account, messageViewInfo) { pool, context ->
                    takeSelectedRenderer(messageViewInfo, pool, context).also {
                        if (it == null) retireSwipeDocument()
                    }
                }
            }

            if (account.isOpenPgpProviderConfigured()) {
                messageTopView.messageHeaderView.setCryptoStatusDisabled()
            } else {
                messageTopView.messageHeaderView.hideCryptoStatus()
            }
        }

        if (remainder and 1L != 0L) messageTopView.disableDownloadButton()
        if (remainder and 2L != 0L) messageTopView.showRemainderFailure((remainder ushr 2).toInt())
        if (messageViewInfo.subject != null) {
            displaySubject(messageViewInfo.subject)
        }
        pendingImagePolicy = null
        invalidateMenu()
    }

    private fun hideKeyboard() {
        val activity = activity ?: return

        val inputMethodManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val decorView = activity.window.decorView
        inputMethodManager.hideSoftInputFromWindow(decorView.applicationWindowToken, 0)
    }

    private fun displayHeaderForLoadingMessage(message: LocalMessage) {
        // A swipe can leave the fenced neighbor visible until the selected body arrives.
        // Retire it before rebinding the envelope if the local loader resolved a different source.
        passiveOwner?.let { owner ->
            if (owner.row.account !== account || owner.row.messageReference != message.makeMessageReference() ||
                owner.row.databaseId != message.databaseId || owner.messagePartId != message.messagePartId ||
                owner.bodyStamp == null || owner.bodyStamp != message.readerBodyStamp ||
                owner.generation != ReaderHtmlCache.shared.currentGeneration()
            ) retireSwipeDocument()
        }
        val projection = pendingImagePolicy
        if (projection != null && (projection.databaseId != message.databaseId ||
                projection.messagePartId != message.messagePartId || !ownsSelectedImagePolicy(projection))) {
            retirePendingImagePolicy()
        }
        retirePendingEnvelope()
        val fullscreen = usesFullscreenReaderToolbar()
        pendingControls.forEach { it.restore(fullscreen) }
        pendingControls = emptyList()
        val showStar = !isOutbox
        messageTopView.messageHeaderView.setSenderInToolbar(fullscreen)
        messageTopView.setHeaders(message, account, showStar)
        messageTopView.setReaderHeaderActionOwner(message)
        bindSenderHeading()

        if (account.isOpenPgpProviderConfigured()) {
            messageTopView.messageHeaderView.setCryptoStatusLoading()
        }

        displaySubject(message.subject)
        invalidateMenu()
    }

    private fun displaySubject(subject: String) {
        val displaySubject = subject.ifEmpty { getString(R.string.general_no_subject) }
        messageTopView.setSubject(displaySubject)
    }

    private val messageHeaderClickListener = object : MessageHeaderClickListener {
        override fun onParticipantsContainerClick() {
            if (message == null || !messageTopView.isSelectedReader()) return
            val messageDetailsFragment = MessageDetailsFragment.create(messageReference,
                app.smallthings.email.core.ui.dialog.NativeSheetEdge.fromTrigger(messageTopView.messageHeaderView))
            messageDetailsFragment.cryptoResult = messageCryptoPresenter.cryptoResultAnnotation
            messageDetailsFragment.show(parentFragmentManager, "message_details")
        }

        override fun onViewAllAttachmentsClick() {
            showAttachmentListBottomSheet()
        }
    }

    private fun showAttachmentListBottomSheet(): Boolean {
        val messageViewInfo = mMessageViewInfo ?: return false
        if (!messageTopView.isSelectedReader() || !messageTopView.hasDisplayedMessageBody()) return false

        val rows = persistentListOf<AttachmentListItemModel>().builder()
        messageViewInfo.visibleAttachments { part, locked, _ -> rows.add(AttachmentListItemModel(part, locked)) }
        if (rows.isEmpty()) return false
        attachmentListBottomSheetState.value = AttachmentSheet(messageViewInfo, rows.build())
        return true
    }

    private fun delivery(
        input: DeliveryInput, incoming: MessageViewInfo? = null, reason: Int = 0,
    ): DeliveryOutcome {
        val bound = mMessageViewInfo
        val requested = pendingPlainTextBody
        val replacement = replacementHeader
        var facts = 0
        if (bound != null) facts = facts or 1
        if (bound?.isMessageIncomplete == true) facts = facts or 2
        if (replacement != null) facts = facts or 4
        if (incoming?.message === replacement) facts = facts or 8
        if (requested != null) facts = facts or 16
        if (requested === bound) facts = facts or 32
        if (incoming?.message === bound?.message) facts = facts or 64
        if (incoming?.textPlainFormatted != null) facts = facts or 128
        val step = NativeMessageCapability.delivery(remainder, input, facts, reason)
        val outcome = DeliveryOutcome.entries[(step and 255L).toInt()]
        // Only probe the live selection for an eligible click. A rejected or
        // throwing probe must not overwrite a nested callback's state.
        if (outcome == DeliveryOutcome.Download && !messageTopView.isSelectedReader()) return DeliveryOutcome.Ignore
        remainder = step ushr 8
        return outcome
    }

    private fun onDownloadButtonClicked() {
        if (delivery(DeliveryInput.Click) != DeliveryOutcome.Download) return
        replacementHeader = null
        messageTopView.disableDownloadButton()
        messageLoaderHelper.downloadCompleteMessage()
    }

    /**
     * Called from UI thread when user select Delete
     */
    fun onDelete() = dispatchReaderAction {
        val message = message ?: return@dispatchReaderAction

        if (interactionSettings.isConfirmDelete ||
            interactionSettings.isConfirmDeleteStarred &&
            message.isSet(Flag.FLAGGED)
        ) {
            pendingDeleteConfirmation = UiDeleteRow(messageReference, message.databaseId, message.uidValidity)
            showDialog(R.id.dialog_confirm_delete)
        } else {
            delete(UiDeleteRow(messageReference, message.databaseId, message.uidValidity))
        }
    }

    internal fun mcpReaderFormatRevision(reference: MessageReference, databaseId: Long, messagePartId: Long): String? {
        if (!ownsMcpReaderFormat(reference, databaseId, messagePartId)) return null
        return mcpFormatRevision ?: UUID.randomUUID().toString().also { mcpFormatRevision = it }
    }

    internal fun applyMcpReaderFormat(
        reference: MessageReference,
        databaseId: Long,
        messagePartId: Long,
        revision: String,
        format: McpReaderFormat,
    ): String {
        if (mcpFormatRevision != revision || !ownsMcpReaderFormat(reference, databaseId, messagePartId)) {
            throw McpAppNavigationException("reader_target_changed")
        }
        if (isRenderPlainFormat() == (format == McpReaderFormat.PLAIN)) return "unchanged"
        when (format) {
            McpReaderFormat.PLAIN -> if (!onDisplayPlainText(reportUnavailable = false)) {
                throw McpAppNavigationException("reader_format_unavailable")
            }
            McpReaderFormat.HTML -> onDisplayHTML()
        }
        return "format_requested"
    }

    private fun ownsMcpReaderFormat(reference: MessageReference, databaseId: Long, messagePartId: Long): Boolean {
        val local = message ?: return false
        val root = view ?: return false
        return reference == messageReference && local.makeMessageReference() == reference &&
            local.databaseId == databaseId && local.messagePartId == messagePartId && !local.isSet(Flag.DELETED) &&
            mMessageViewInfo?.message === local && !attachmentMetadataLoadFailed &&
            ::account.isInitialized && accountManager.tryGetLoadedAccount(reference.accountId) === account &&
            root.isAttachedToWindow && root.isShown && root.hasWindowFocus() &&
            messageTopView.isSelectedReader() && bodyPresented && messageTopView.hasDisplayedMessageBody()
    }

    private fun onDisplayPlainText(reportUnavailable: Boolean = true): Boolean {
        val readableBody = mMessageViewInfo?.takeIf {
            it.text != null && it.textPlainFormatted == null &&
                messageTopView.hasDisplayedMessageBody()
        }
        if (readableBody?.isMessageIncomplete == true && messageLoaderHelper.isReaderSourceUnavailableFor(readableBody.message)) {
            if (reportUnavailable && messageTopView.isSelectedReader()) {
                Toast.makeText(requireContext(), R.string.status_loading_error, Toast.LENGTH_SHORT).show()
            }
            return false
        }
        pendingPlainTextBody = readableBody
        messageTopView.renderPlainFormat = true
        invalidateMenu()
        if (readableBody == null || !messageLoaderHelper.retryFailedPlainTextExtraction(readableBody.message)) {
            messageLoaderHelper.setIncludePlainText(true)
        }
        if (readableBody == null) {
            val info = mMessageViewInfo
            if (info != null && (info.textPlainFormatted != null || info.text == null)) {
                showMessage(info)
            }
        }
        return true
    }

    private fun restoreReadableFormat() {
        pendingPlainTextBody = null
        if (messageTopView.renderPlainFormat) {
            messageTopView.renderPlainFormat = false
            invalidateMenu()
        }
    }

    private fun onDisplayHTML() {
        (parentFragment as? MessageViewContainerFragment)?.chooseRichBody(messageReference)
        messageTopView.readableOnly = false
        messageTopView.renderPlainFormat = false
        invalidateMenu()
        mMessageViewInfo?.takeUnless { it === pendingPlainTextBody }?.let { showMessage(it) }
    }

    private fun isRenderPlainFormat(): Boolean {
        return messageTopView.renderPlainFormat
    }

    private fun delete(row: UiDeleteRow) {
        if (row.reference != messageReference || row.databaseId != message?.databaseId) return
        if (isOutbox) {
            val reference = messageReference
            performOutboxDeleteIfAvailable(outboxActionsController, listOf(reference)) {
                if (reference == messageReference) deleteConfirmedMessage(row)
            }
        } else {
            deleteConfirmedMessage(row)
        }
    }

    private fun deleteConfirmedMessage(row: UiDeleteRow) {
        val host = activity as? MessageHomeActivity ?: return
        if (messageReference != row.reference || message?.databaseId != row.databaseId) return
        val pane = parentFragment as? MessageViewContainerFragment
        val navigation = pane?.stableReaderActionEpoch(this)
        host.stageUiDeletion(listOf(row), threaded = false) {
            if (pane != null && navigation != null && pane.stableReaderActionEpoch(this) == navigation &&
                messageReference == row.reference && row.matchesDeleteNavigationSource(message, pane.currentReaderRow(row.reference))
            ) {
                fragmentListener.performNavigationAfterMessageRemoval()
            }
        }
    }

    private fun refileMessage(destinationFolderId: Long, reference: MessageReference) {
        fragmentListener.performNavigationAfterMessageRemoval()
        messagingController.moveMessage(reference.accountId, reference.folderId, reference, destinationFolderId)
    }

    fun onReply(forceReplyAction: Boolean = false) = send(if (forceReplyAction) Cmd.DirectReply else Cmd.Reply)
    fun onReplyAll() = send(Cmd.ReplyAll)
    fun onForward() = send(Cmd.Forward)
    private fun onForwardAsAttachment() = send(Cmd.ForwardAttachment)
    private fun onEditAsNewMessage() = send(Cmd.Edit)
    fun onMove() = send(Cmd.Move)
    fun onCopy() = send(Cmd.Copy)
    fun onArchive() = send(Cmd.Archive)
    private fun onSpam() = send(Cmd.Spam)
    fun onToggleRead() = send(Cmd.ToggleRead)
    fun onToggleFlagged() = send(Cmd.ToggleStar)

    private fun send(input: Cmd) = dispatchReaderAction {
        val bound = message ?: return@dispatchReaderAction
        val ref = messageReference
        val owner = account
        val spam = if (input == Cmd.Spam) owner.spamFolderId else null
        if (input == Cmd.Spam && spam == null) return@dispatchReaderAction
        val mask = when (input) {
            Cmd.Move, Cmd.Archive, Cmd.Copy, Cmd.Spam -> currentRefileActions { spam ?: owner.spamFolderId }.mask
            else -> 0
        }
        val fact = when (input) {
            Cmd.Reply -> ReplyAction.REPLY_ALL in replyAllStrategy.getReplyActions(owner, bound).additionalActions
            Cmd.ToggleRead -> bound.isSet(Flag.SEEN)
            Cmd.ToggleStar -> bound.isSet(Flag.FLAGGED)
            else -> false
        }
        val first = NativeMessageCapability.effect(input, mask, isOutbox, fact)
        val ready = when (first) {
            Cmd.CheckMove -> messagingController.isMoveCapable(ref)
            Cmd.CheckCopy -> messagingController.isCopyCapable(ref)
            else -> null
        }
        val effect = if (ready == null) first else NativeMessageCapability.effect(
            input, mask, isOutbox, ready && spam != null && interactionSettings.isConfirmSpam, if (ready) 1 else 0,
        )
        if (message !== bound || account !== owner || ref != messageReference || bound.isSet(Flag.DELETED)) {
            return@dispatchReaderAction
        }
        when (effect) {
            Cmd.ReplySheet -> messageReaderViewModel.event(Event.OpenMessageReaderBottomSheet())
            Cmd.DirectReply -> fragmentListener.onReply(ref, messageCryptoPresenter.decryptionResultForReply)
            Cmd.ReplyAll -> fragmentListener.onReplyAll(ref, messageCryptoPresenter.decryptionResultForReply)
            Cmd.Forward -> fragmentListener.onForward(ref, messageCryptoPresenter.decryptionResultForReply)
            Cmd.ForwardAttachment -> fragmentListener.onForwardAsAttachment(ref, messageCryptoPresenter.decryptionResultForReply)
            Cmd.Edit -> fragmentListener.onEditAsNewMessage(ref)
            Cmd.Unsynced -> Toast.makeText(activity, R.string.move_copy_cannot_copy_unsynced_message, Toast.LENGTH_LONG).show()
            Cmd.Move, Cmd.Copy -> {
                val launcher = if (effect == Cmd.Move) chooseFolderForMoveLauncher else chooseFolderForCopyLauncher
                launcher.launch(ChooseFolderResultContract.Input(
                    accountId = owner.id, currentFolderId = ref.folderId,
                    scrollToFolderId = lastSelectedFolderStore.get(owner.id), messageReference = ref,
                ))
            }
            Cmd.Archive -> {
                fragmentListener.performNavigationAfterMessageRemoval()
                messagingController.archiveMessage(ref)
            }
            Cmd.ConfirmSpam -> {
                pendingSpamConfirmation = Bundle().apply {
                    putString(ARG_REFERENCE, ref.toIdentityString())
                    putLong(SPAM_DESTINATION, spam ?: return@dispatchReaderAction)
                    putLong(SPAM_ROW_ID, bound.databaseId)
                    putLong(SPAM_UID_VALIDITY, bound.uidValidity)
                }
                showDialog(R.id.dialog_confirm_spam)
            }
            Cmd.Spam -> refileMessage(spam ?: return@dispatchReaderAction, ref)
            Cmd.Read, Cmd.Unread, Cmd.Star, Cmd.Unstar -> {
                if (effect == Cmd.Read || effect == Cmd.Unread) {
                    messagingController.setMessageRead(owner.id, bound, effect == Cmd.Read)
                } else {
                    messagingController.setFlag(owner.id, bound.folder.databaseId, listOf(bound), Flag.FLAGGED, effect == Cmd.Star)
                }
                if (message !== bound || account !== owner || ref != messageReference) return@dispatchReaderAction
                messageTopView.setHeaders(bound, owner, true)
                invalidateMenu()
                if (effect == Cmd.Unread) fragmentListener.performNavigationAfterMarkAsUnread()
            }
            else -> Unit
        }
    }

    private fun onMoveToDrafts() {
        val reference = messageReference
        showOutboxDeliveryActions(outboxActionsController, listOf(reference), account.hasDraftsFolder()) {
            if (reference == messageReference) fragmentListener.performNavigationAfterMessageRemoval()
        }
    }

    @Deprecated("Switch to Activity Result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode and REQUEST_MASK_LOADER_HELPER == REQUEST_MASK_LOADER_HELPER) {
            val maskedRequestCode = requestCode xor REQUEST_MASK_LOADER_HELPER
            messageLoaderHelper.onActivityResult(maskedRequestCode, resultCode, data)
        } else if (requestCode and REQUEST_MASK_CRYPTO_PRESENTER == REQUEST_MASK_CRYPTO_PRESENTER) {
            val maskedRequestCode = requestCode xor REQUEST_MASK_CRYPTO_PRESENTER
            messageCryptoPresenter.onActivityResult(maskedRequestCode, resultCode, data)
        }
    }

    private fun onMessageDetailsResult(requestKey: String, result: Bundle) {
        val pager = parentFragment as? MessageViewContainerFragment
        if (pager != null && (!pager.isActive || pager.messageReference != messageReference)) return
        when (val action = result.getString(MessageDetailsFragment.RESULT_ACTION)) {
            MessageDetailsFragment.ACTION_SEARCH_KEYS -> {
                messageCryptoPresenter.onClickSearchKey()
            }

            MessageDetailsFragment.ACTION_SHOW_WARNING -> {
                messageCryptoPresenter.onClickShowCryptoWarningDetails()
            }

            else -> {
                error("Unsupported action: $action")
            }
        }
    }

    private fun onDocumentDestinationResult(uri: Uri?) {
        val request = pendingDocumentRequest
        if (uri == null) {
            pendingDocumentRequest = null
            return
        }
        require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "content: URI required" }
        if (request == null) {
            showDocumentSaveFailure()
            return
        }
        pendingDocumentRequest = request.withDestination(uri)
        completePendingDocument()
    }

    private fun completePendingDocument() {
        val request = pendingDocumentRequest ?: return
        if (view == null) return
        val resolution = request.resolve(messageReference, mMessageViewInfo, attachmentMetadataLoadFailed)
        if (pendingDocumentRequest !== request || resolution == ReaderDocumentRequest.Resolution.Waiting) return

        pendingDocumentRequest = null
        when (resolution) {
            ReaderDocumentRequest.Resolution.Waiting -> Unit
            ReaderDocumentRequest.Resolution.Unavailable -> showDocumentSaveFailure()
            is ReaderDocumentRequest.Resolution.SaveAttachments -> resolution.attachments.forEach { attachment ->
                createAttachmentController(attachment)
                    .saveAttachmentToDirectory(viewLifecycleOwner.lifecycleScope, resolution.directory)
            }
            is ReaderDocumentRequest.Resolution.ExportMessage -> exportEmlTo(resolution.destination)
            is ReaderDocumentRequest.Resolution.SaveAttachment -> createAttachmentController(resolution.attachment)
                .saveAttachmentTo(viewLifecycleOwner.lifecycleScope, resolution.destination)
        }
    }

    private fun exportEmlTo(destination: Uri) {
        val context = requireContext().applicationContext
        confirmedMessageExport.start(
            source = RawMessageProvider.getRawMessageUri(messageReference).toKmpUri(),
            destination = destination.toKmpUri(),
            onFailure = {
                Toast.makeText(context, R.string.message_view_status_attachment_not_saved, Toast.LENGTH_LONG).show()
            },
        )
    }

    private fun showDocumentSaveFailure() {
        Toast.makeText(requireContext(), R.string.message_view_status_attachment_not_saved, Toast.LENGTH_LONG).show()
    }

    private fun completeRefile(command: Cmd, picker: ChooseFolderResultContract.Result? = null, spam: Bundle? = null) {
        if (picker == null && spam == null) return
        val reference = messageReference
        if (picker != null && picker.messageReference != reference.toIdentityString()) return
        val pager = parentFragment as? MessageViewContainerFragment ?: return
        if (!isActive || !pager.isActive || pager.messageReference != reference ||
            (spam != null && spam.getString(ARG_REFERENCE) != reference.toIdentityString())) return
        val destination = spam?.getLong(SPAM_DESTINATION, -1L) ?: checkNotNull(picker).folderId
        val bound = message
        if (bound != null && (bound.makeMessageReference() != reference || bound.isSet(Flag.DELETED) ||
                (spam != null && (spam.containsKey(SPAM_ROW_ID) && bound.databaseId != spam.getLong(SPAM_ROW_ID) ||
                    spam.containsKey(SPAM_UID_VALIDITY) && bound.uidValidity != spam.getLong(SPAM_UID_VALIDITY))))) return

        // A result is not a fresh tap. Pick only the probe required by this receipt.
        val plan = NativeMessageCapability.refileReply(command, bound != null)
        val copy = plan and 4 != 0
        val admitted = when (plan and 3) {
            1 -> currentRefileActions().mask and (plan ushr 4) != 0
            2 -> pager.currentReaderRow(reference)?.isInOutbox != true && (if (copy) {
                messagingController.isCopyCapable(reference.accountId)
            } else {
                messagingController.isMoveCapable(reference.accountId)
            })
            3 -> NativeMessageCapability.canConfirmSpam(
                destination, reference.folderId, isOutbox,
                configuredSpam = { accountManager.findById(reference.accountId)?.spamFolderId },
                supportsMove = { messagingController.isMoveCapable(reference.accountId) },
            )
            else -> false
        }
        if (!admitted) return
        val rowCapable = if (copy) messagingController.isCopyCapable(reference) else messagingController.isMoveCapable(reference)
        if (!rowCapable) return
        if (plan and 8 != 0) lastSelectedFolderStore.set(reference.accountId, destination)
        if (copy) messagingController.copyMessage(reference.accountId, reference.folderId, reference, destination)
        else refileMessage(destination, reference)
    }

    @OptIn(ExperimentalTime::class)
    private fun onExportEml() {
        if (pendingDocumentRequest != null) return
        val subject = message?.subject ?: ""
        val dateMillis = (message?.sentDate ?: message?.internalDate)?.time
        val localDateTime = if (dateMillis != null) {
            Instant.fromEpochMilliseconds(dateMillis)
                .toLocalDateTime(TimeZone.UTC)
        } else {
            // Fallback to current local time if message has no dates
            Instant.fromEpochMilliseconds(System.currentTimeMillis())
                .toLocalDateTime(TimeZone.currentSystemDefault())
        }
        val suggestedName = fileNameSuggester.suggestFileName(subject, localDateTime, "eml")
        launchDocument(ReaderDocumentRequest.exportMessage(messageReference)) {
            createDocumentLauncher.launch(CreateDocumentResultContract.Input(title = suggestedName, mimeType = "message/rfc822"))
        }
    }

    private fun onSendAlternate() = dispatchReaderAction {
        val message = message ?: return@dispatchReaderAction

        val privacyAccount = accountManager.findById(account.id) ?: return@dispatchReaderAction
        val shareIntent = shareIntentBuilder.createShareIntent(message, privacyAccount.isHideTimeZone)
        val shareTitle = getString(R.string.send_alternate_chooser_title)
        val chooserIntent = Intent.createChooser(shareIntent, shareTitle)

        startActivity(chooserIntent)
    }

    private fun showDialog(dialogId: Int) {
        val fragment = when (dialogId) {
            R.id.dialog_confirm_delete -> ConfirmationDialogFragment.newDestructiveInstance(
                dialogId, getString(R.string.dialog_confirm_delete_title),
                getString(R.string.dialog_confirm_delete_message),
                getString(R.string.dialog_confirm_delete_confirm_button),
                getString(R.string.dialog_confirm_delete_cancel_button),
            )
            R.id.dialog_confirm_spam -> ConfirmationDialogFragment.newInstance(
                dialogId, getString(R.string.dialog_confirm_spam_title),
                resources.getQuantityString(R.plurals.dialog_confirm_spam_message, 1, 1),
                getString(R.string.dialog_confirm_spam_confirm_button),
                getString(R.string.dialog_confirm_spam_cancel_button),
            )
            else -> error("Unknown reader dialog")
        }
        fragment.setTargetFragment(this, dialogId)
        fragment.show(parentFragmentManager, getDialogTag(dialogId))
    }

    private fun getDialogTag(dialogId: Int): String {
        return String.format(Locale.US, "dialog-%d", dialogId)
    }

    override fun doPositiveClick(dialogId: Int) {
        if (dialogId == R.id.dialog_confirm_delete) {
            val row = pendingDeleteConfirmation ?: return
            pendingDeleteConfirmation = null
            if (!isActive || view == null || !isResumed) return
            delete(row)
        } else if (dialogId == R.id.dialog_confirm_spam) {
            val request = pendingSpamConfirmation ?: return
            pendingSpamConfirmation = null
            completeRefile(Cmd.Spam, spam = request)
        }
    }

    override fun doNegativeClick(dialogId: Int) {
        if (dialogId == R.id.dialog_confirm_spam) pendingSpamConfirmation = null
    }

    override fun dialogCancelled(dialogId: Int) = doNegativeClick(dialogId)

    private val isOutbox: Boolean
        get() = message?.folder?.type == FolderType.OUTBOX

    private fun onUnsubscribe() {
        val intent = when (val unsubscribeUri = preferredUnsubscribeUri) {
            is MailtoUnsubscribeUri -> {
                Intent(requireContext(), MessageCompose::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = unsubscribeUri.uri
                    putExtra(MessageCompose.EXTRA_ACCOUNT, messageReference.accountId.toString())
                }
            }

            is HttpsUnsubscribeUri -> {
                Intent(Intent.ACTION_VIEW, unsubscribeUri.uri)
            }

            else -> error("Unknown UnsubscribeUri - $unsubscribeUri")
        }

        startActivity(intent)
    }

    override fun showAttachmentLoadingDialog(
        attachment: AttachmentViewInfo,
        onCancel: () -> Unit,
    ): AttachmentDisplayController.DownloadProgress = showAttachmentDownloadProgress(
        activity = requireActivity(),
        lifecycle = viewLifecycleOwner.lifecycle,
        bytes = attachment.size,
        onCancel = onCancel,
    )

    override fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        messageTopView.refreshAttachmentThumbnail(attachment)
    }

    internal fun pauseSelectedFrame() {
        retireReaderActionMenu()
        mcpFormatRevision = null
        cancelPendingReaderStart()
        retireFailedReaderHeader()
        if (view != null && ::messageTopView.isInitialized) {
            messageTopView.clearFirstGeometryTrace()
            messageTopView.pauseSelectedFrame()
        }
    }

    private fun preparePressedLayout() {
        val loaded = message ?: return
        if (mMessageViewInfo != null || attachmentMetadataLoadFailed || !messageTopView.isSelectedReader()) return
        val pager = parentFragment as? MessageViewContainerFragment ?: return
        val press = pager.pressedRenderer ?: return
        if (pager.messageReference == messageReference && press.reference == messageReference) {
            messageTopView.preparePressedLayout(press, loaded, account, neighborFactory::currentPressedAccount)
        }
    }

    internal fun onReaderSelected() {
        val parent = parentFragment as? MessageViewContainerFragment ?: return
        if (parent.messageReference != messageReference) return
        startReaderLoad()
        if (view != null) {
            messageTopView.resumeReaderPresentation()
            preparePressedLayout()
        }
        bindSenderHeading()
        markMessageAsOpened()
        if (bodyPresented || emptyWindowPresented) parent.prepareNextInFolder(messageReference)
    }

    internal fun markMessageAsOpened() {
        val message = message ?: return
        if (!isActive || !isResumed || wasMessageMarkedAsOpened) return
        val parent = parentFragment as? MessageViewContainerFragment ?: return
        if (!parent.isActive || parent.messageReference != messageReference) return
        messagingController.markMessageAsOpened(account.id, message)
        wasMessageMarkedAsOpened = true
    }

    private val messageCryptoMvpView: MessageCryptoMvpView = object : MessageCryptoMvpView {
        override fun redisplayMessage() {
            messageLoaderHelper.asyncReloadMessage()
        }

        @Throws(SendIntentException::class)
        override fun startPendingIntentForCryptoPresenter(intentSender: IntentSender, requestCode: Int) {
            val maskedRequestCode = requestCode or REQUEST_MASK_CRYPTO_PRESENTER
            OpenPgpIntentStarter.startIntentSenderForResult(this@MessageViewFragment, intentSender, maskedRequestCode)
        }

        override fun restartMessageCryptoProcessing() {
            pendingPlainTextBody = null
            messageTopView.setToLoadingState()
            messageLoaderHelper.asyncRestartMessageCryptoProcessing()
        }

        override fun showCryptoConfigDialog() {
            AccountSettingsActivity.startCryptoSettings(requireActivity(), account.id.toString())
        }
    }

    interface MessageViewFragmentListener {
        fun onForward(messageReference: MessageReference, decryptionResultForReply: Parcelable?)
        fun onForwardAsAttachment(messageReference: MessageReference, decryptionResultForReply: Parcelable?)
        fun onEditAsNewMessage(messageReference: MessageReference)
        fun onReplyAll(messageReference: MessageReference, decryptionResultForReply: Parcelable?)
        fun onReply(messageReference: MessageReference, decryptionResultForReply: Parcelable?)
        fun setProgress(enable: Boolean)
        fun performNavigationAfterMessageRemoval()
        fun performNavigationAfterMarkAsUnread()
    }

    private fun retainFailedReaderHeader(owner: View, local: LocalMessage?): Boolean {
        if (local == null || local !== message || local.makeMessageReference() != messageReference ||
            local.isSet(Flag.DELETED) || !messageTopView.isSelectedReader() || !::account.isInitialized ||
            accountManager.tryGetLoadedAccount(messageReference.accountId) !== account
        ) return false
        val header = messageTopView.messageHeaderView
        if (header.visibility != View.VISIBLE) return false

        val boundAccount = account
        val databaseId = local.databaseId
        failedHeaderDatabaseId = databaseId
        disablePendingHeaderControls(header)
        mountedSenderHeading?.apply {
            isClickable = false
            isFocusable = false
        }
        // This extra observation exists only while a local envelope is retained by failure or Retry.
        val observation = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            accountManager.observeById(boundAccount.id).collect { current ->
                if (view === owner && current !== boundAccount && failedHeaderDatabaseId == databaseId) {
                    retireFailedReaderHeader()
                }
            }
        }
        failedHeaderAccountObservation = observation
        observation.start()
        return failedHeaderDatabaseId != null
    }

    private fun retireFailedReaderHeader() {
        if (failedHeaderDatabaseId == null) return
        failedHeaderDatabaseId = null
        failedHeaderAccountObservation?.cancel()
        failedHeaderAccountObservation = null
        if (view != null) {
            clearSenderHeading()
            messageTopView.hideHeaderView()
        }
    }

    private fun showReaderLoadFailure(reason: Int, header: LocalMessage? = null, coverRetry: Boolean = false) {
        val container = parentFragment as? MessageViewContainerFragment
        if (container != null && container.pressedRenderer?.reference == messageReference) container.releasePressedRenderer()
        retireSwipeDocument()
        retirePendingEnvelope()
        retirePendingImagePolicy()
        hideLoadingHeader()
        val owner = view ?: return
        val reference = messageReference
        retireFailedReaderHeader()
        val keepHeader = retainFailedReaderHeader(owner, header)
        remainder = 0L
        replacementHeader = null
        message = null
        messageTopView.setReaderHeaderActionOwner(null)
        retireReaderActionMenu()
        if (!keepHeader) clearSenderHeading()
        pendingPlainTextBody = null
        bindDecodedMessageInfo(null)
        preferredUnsubscribeUri = null
        attachmentMetadataLoadFailed = true
        completePendingDocument()
        messageTopView.showLoadFailure(reason, keepHeader) {
            if (view === owner && messageReference == reference) {
                attachmentMetadataLoadFailed = false
                messageTopView.setToLoadingState()
                if (coverRetry) messageTopView.presentPendingBody()
                when (startPhase(StartInput.Retry)) {
                    StartEffect.StartAgain -> startReaderLoad()
                    StartEffect.RetryLoader -> retryAttachedReader(reference)
                    else -> Unit
                }
            }
        }
        dismissReaderDialog()
        if (readerLoadStarted && messageReaderViewModel.state.value.showReaderActionsBottomSheet) {
            messageReaderViewModel.event(Event.CloseMessageReaderBottomSheet())
        }
        retireAttachmentSheet()
        invalidateMenu()
    }

    private fun retryAttachedReader(reference: MessageReference) {
        val refreshed = accountManager.findById(reference.accountId)
        val sameAccountSnapshot = refreshed === account
        if (!sameAccountSnapshot) retireFailedReaderHeader()
        val retryAccount = refreshed?.takeIf { hasSameReaderAccount(account, it) }
        if (retryAccount != null) {
            account = retryAccount
            if (sameAccountSnapshot) refreshLoadingHeader((parentFragment as? MessageViewContainerFragment)?.currentMessageList)
        }
        messageLoaderHelper.retryReaderLoad(retryAccount)
    }

    private fun onReaderDownloadFailure(reason: Int, header: LocalMessage? = null) {
        if (view == null) return
        when (delivery(DeliveryInput.DownloadFailed, reason = reason)) {
            DeliveryOutcome.InlineFailure -> {
                replacementHeader = null
                messageTopView.showRemainderFailure(reason)
            }
            DeliveryOutcome.LoadFailure -> showReaderLoadFailure(reason, header)
            else -> return
        }
    }

    private fun reportRemainderFailure(outcome: DeliveryOutcome) {
        if (outcome == DeliveryOutcome.RestoreThenFail) restoreReadableFormat()
        // Restoration invalidates menus and may re-enter. Re-sample the view
        // and delivery owner rather than applying the pre-restoration state.
        onReaderDownloadFailure(R.string.status_loading_error)
    }

    private val messageLoaderCallbacks: MessageLoaderCallbacks = object : MessageLoaderCallbacks {
        override fun onMessageDataLoadFinished(message: LocalMessage) {
            when (delivery(DeliveryInput.Header)) {
                DeliveryOutcome.HoldHeader -> {
                    replacementHeader = message
                    return
                }
                DeliveryOutcome.BindHeader -> Unit
                else -> return
            }
            pendingPlainTextBody = null
            bindDecodedMessageInfo(null)
            preferredUnsubscribeUri = null
            readerQaTrace?.mark("header-bind-start")
            retireFailedReaderHeader()
            this@MessageViewFragment.message = message
            noteActionRow((parentFragment as? MessageViewContainerFragment)?.currentMessageList)
            if (NativeMessageCapability.actionBindingRevoked(actionLeaseState)) freshActionHeader = message

            displayHeaderForLoadingMessage(message)
            readerQaTrace?.mark("header-bound")
            messageTopView.setToLoadingState(keepPendingImageConsent = pendingImagePolicy != null)
            preparePressedLayout()
            markMessageAsOpened()
        }

        override fun onMessageDataLoadFailed() {
            when (val outcome = delivery(DeliveryInput.HeaderFailed)) {
                DeliveryOutcome.RestoreThenFail, DeliveryOutcome.FailRemainder -> reportRemainderFailure(outcome)
                DeliveryOutcome.LoadFailure -> showReaderLoadFailure(R.string.status_loading_error)
                else -> return
            }
        }

        override fun onMessageViewInfoLoadFinished(messageViewInfo: MessageViewInfo) {
            when (delivery(DeliveryInput.Decoded, messageViewInfo)) {
                DeliveryOutcome.Replace -> {
                    val replacement = checkNotNull(replacementHeader)
                    replacementHeader = null
                    message = replacement
                    displayHeaderForLoadingMessage(replacement)
                }
                DeliveryOutcome.Show -> Unit
                else -> return
            }
            val freshHeader = freshActionHeader
            val decodedLease = NativeMessageCapability.actionDecoded(
                actionLeaseState, freshHeader != null && freshHeader === messageViewInfo.message,
            )
            if (decodedLease != actionLeaseState) {
                actionLeaseState = decodedLease
                freshActionHeader = null
            }
            readerQaTrace?.mark("extract-delivered")
            pendingPlainTextBody = null
            bindDecodedMessageInfo(messageViewInfo)
            attachmentMetadataLoadFailed = false
            showMessage(messageViewInfo)
            preferredUnsubscribeUri = messageViewInfo.preferredUnsubscribeUri
            completePendingDocument()
        }

        override fun onMessageViewInfoLoadFailed(messageViewInfo: MessageViewInfo) {
            when (val outcome = delivery(DeliveryInput.DecodeFailed, messageViewInfo)) {
                DeliveryOutcome.RestoreThenFail, DeliveryOutcome.FailRemainder -> return reportRemainderFailure(outcome)
                DeliveryOutcome.FormatFailure -> {
                    val reportFailure = messageTopView.renderPlainFormat && messageTopView.isSelectedReader()
                    restoreReadableFormat()
                    if (reportFailure) {
                        Toast.makeText(requireContext(), R.string.status_loading_error, Toast.LENGTH_SHORT).show()
                    }
                    return
                }
                DeliveryOutcome.LoadFailure -> {
                    showReaderLoadFailure(R.string.status_loading_error, messageViewInfo.message as? LocalMessage)
                    return
                }
                DeliveryOutcome.ShowFailure -> Unit
                else -> return
            }
            bindDecodedMessageInfo(null)
            attachmentMetadataLoadFailed = true
            showMessage(messageViewInfo)
            preferredUnsubscribeUri = null
            completePendingDocument()
        }

        override fun setLoadingProgress(current: Int, max: Int) {
            if (view != null) messageTopView.setSelectedLoadingProgress(current, max)
        }

        override fun onDownloadErrorMessageNotFound() {
            onReaderDownloadFailure(R.string.status_invalid_id_error)
        }

        override fun onDownloadErrorNetworkError() {
            onReaderDownloadFailure(R.string.status_network_error, message)
        }

        override fun startIntentSenderForMessageLoaderHelper(intentSender: IntentSender, requestCode: Int): Boolean {
            if (!isActive) return false

            val maskedRequestCode = requestCode or REQUEST_MASK_LOADER_HELPER
            OpenPgpIntentStarter.startIntentSenderForResult(
                this@MessageViewFragment,
                intentSender,
                maskedRequestCode,
            )
            return true
        }
    }

    override fun onViewAttachment(attachment: AttachmentViewInfo) {
        if (!attachment.hasReaderActions) return
        createAttachmentController(attachment).viewAttachment(viewLifecycleOwner.lifecycleScope)
    }

    fun onSaveAllAttachments() {
        if (pendingDocumentRequest != null) return
        val attachments = mMessageViewInfo?.attachments.orEmpty().filter { it.canSaveToReaderDirectory }
        if (attachments.isEmpty()) return
        val request = ReaderDocumentRequest.saveAttachmentsToDirectory(messageReference, attachments)
            ?: return showDocumentSaveFailure()
        launchDocument(request) { openDocumentTreeLauncher.launch(null) }
    }

    override fun onSaveAttachment(attachment: AttachmentViewInfo) {
        if (pendingDocumentRequest != null || !attachment.hasReaderActions) return
        val mimeType = requireNotNull(attachment.mimeType) {
            "Invalid attachment type. The mimeType is null. Attachment = $attachment"
        }

        launchDocument(ReaderDocumentRequest.saveAttachment(messageReference, attachment)) {
            createDocumentLauncher.launch(CreateDocumentResultContract.Input(
                title = attachment.displayName ?: getString(MessageReaderR.string.unnamed_attachment_title),
                mimeType = MimeTypeUtil.getAttachmentType(attachment.displayName, mimeType),
            ))
        }
    }

    private inline fun launchDocument(request: ReaderDocumentRequest, launch: () -> Unit) {
        if (pendingDocumentRequest != null) return
        pendingDocumentRequest = request
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            // A synchronous result can already have transferred or replaced this request.
            if (pendingDocumentRequest !== request) return
            pendingDocumentRequest = null
            Toast.makeText(requireContext(), R.string.error_activity_not_found, Toast.LENGTH_LONG).show()
        }
    }

    private fun createAttachmentController(attachment: AttachmentViewInfo): AttachmentController {
        return AttachmentController(
            context = requireContext(),
            controller = attachmentLoadingController,
            attachmentDisplayController = this,
            attachment = attachment,
            logger = logger,
            downloadMutex = attachmentDownloads,
        )
    }

    private fun invalidateMenu() {
        activity?.invalidateMenu()
    }

    companion object {
        const val REQUEST_MASK_LOADER_HELPER = 1 shl 8
        const val REQUEST_MASK_CRYPTO_PRESENTER = 1 shl 9

        private const val ARG_REFERENCE = "reference"
        private const val ARG_SHOW_ACCOUNT_INDICATOR = "showAccountIndicator"

        private const val STATE_WAS_MESSAGE_MARKED_AS_OPENED = "wasMessageMarkedAsOpened"
        private const val STATE_IS_ACTIVE = "isActive"
        private const val STATE_DELETE_UID_VALIDITY = "deleteUidValidity"
        private const val STATE_DELETE_ROW_ID = "deleteRowId"
        private const val STATE_DELETE_REFERENCE = "deleteReference"
        private const val STATE_SPAM_CONFIRMATION = "spamConfirmation"
        private const val SPAM_DESTINATION = "destinationFolderId"
        private const val SPAM_ROW_ID = "spamRowId"
        private const val SPAM_UID_VALIDITY = "spamUidValidity"
        private const val STATE_DOCUMENT_REQUEST = "documentRequest"

        fun newInstance(reference: MessageReference, showAccountIndicator: Boolean): MessageViewFragment {
            return MessageViewFragment().withArguments {
                putString(ARG_REFERENCE, reference.toIdentityString())
                putBoolean(ARG_SHOW_ACCOUNT_INDICATOR, showAccountIndicator)
            }
        }
    }
}

/** A reader view owns its two menu glyphs across AppCompat menu replacements. */
internal class ReaderToggleIcons(private val context: Context) {
    private val configuration = Configuration(context.resources.configuration)
    private var theme = context.theme
    private val tint = TypedValue()
    private var tintData = 0
    private var tintResource = 0
    private val icons = mutableMapOf<Boolean, Drawable?>()

    fun forMessage(isRead: Boolean): Drawable? {
        val currentTheme = context.theme
        val hasTint = currentTheme.resolveAttribute(androidx.appcompat.R.attr.colorControlNormal, tint, true)
        val currentTintData = if (hasTint) tint.data else 0
        val currentTintResource = if (hasTint) tint.resourceId else 0
        val currentConfiguration = context.resources.configuration
        if (theme !== currentTheme || configuration != currentConfiguration ||
            tintData != currentTintData || tintResource != currentTintResource
        ) {
            icons.clear()
            configuration.setTo(currentConfiguration)
            theme = currentTheme
            tintData = currentTintData
            tintResource = currentTintResource
        }
        return icons.getOrPut(isRead) {
            val id = if (isRead) R.drawable.ic_mark_email_unread else R.drawable.ic_mark_email_read
            ContextCompat.getDrawable(context, id)
        }
    }
}

/** A failed body load can clear the envelope after Delete has already validated the original row. */
internal fun UiDeleteRow.matchesDeleteNavigationSource(envelope: LocalMessage?, indexed: MessageListItem?): Boolean {
    if (envelope != null) return envelope.databaseId == databaseId && envelope.uidValidity == uidValidity && envelope.makeMessageReference() == reference
    return indexed != null && indexed.databaseId == databaseId && indexed.uidValidity == uidValidity && indexed.messageReference == reference
}
