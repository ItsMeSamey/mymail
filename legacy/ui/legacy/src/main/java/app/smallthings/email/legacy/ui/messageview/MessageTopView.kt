package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.core.android.common.contact.ContactPermissionResolver
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.MessageHeader
import app.smallthings.email.legacy.view.ReaderHeaderFooter
import app.smallthings.email.legacy.view.ThemeUtils
import app.smallthings.email.legacy.view.ToolableViewAnimator
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.base.loader.LOADING_INDICATOR_DELAY
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import smallthingz.ui.components.NativeBackdropBinding
import smallthingz.ui.components.NativeDeterminateLinearProgress
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeTextRole
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import app.smallthings.email.core.preference.BodyContentType
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import java.util.function.Supplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class MessageTopView(
    context: Context,
    attrs: AttributeSet?,
) : LinearLayout(context, attrs), KoinComponent {

    private val contactRepository: ContactRepository by inject()
    private val contactPermissionResolver: ContactPermissionResolver by inject()
    private val accountManager: LegacyAccountManager by inject()
    private val visualSettingsPrefManager: DisplayVisualSettingsPreferenceManager by inject()
    private val contactImageGate = ReaderContactImageGate()

    private lateinit var layoutInflater: LayoutInflater

    private lateinit var viewAnimator: ToolableViewAnimator
    private lateinit var progressSlot: FrameLayout
    private var progressText: NativeXmlTextView? = null
    private lateinit var progressEnvironment: ReverbUiEnvironment
    private var pageBackdrop: NativeBackdropBinding? = null
    private var pendingBackdrop: NativeBackdropBinding? = null
    private var pendingCover: TextView? = null
    private var pendingZoomPercent = 100
    private var previousBodyAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var previousBodyFocusability = FOCUS_BEFORE_DESCENDANTS
    internal var onNativeLoadingFeedback: (() -> Unit)? = null

    private fun showPendingCover(show: Boolean) {
        val cover = pendingCover ?: return
        cover.visibility = if (show) VISIBLE else GONE
        viewAnimator.importantForAccessibility = if (show) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else previousBodyAccessibility
        viewAnimator.descendantFocusability = if (show) FOCUS_BLOCK_DESCENDANTS else previousBodyFocusability
        if (show && viewAnimator.hasFocus()) viewAnimator.clearFocus()
        if (!show) onNativeLoadingFeedback?.invoke()
    }

    internal fun presentPendingBody(text: CharSequence, zoomPercent: Int = 100) {
        val cover = findViewById<TextView>(R.id.reader_pending_excerpt)
        if (pendingCover == null) {
            pendingCover = cover
            previousBodyAccessibility = viewAnimator.importantForAccessibility
            previousBodyFocusability = viewAnimator.descendantFocusability
            // The surrounding scroll view and pager can still intercept a drag.
            cover.setOnTouchListener { _, _ -> true }
            val ui = context.reverbUiEnvironment()
            val retained = pendingBackdrop
            if (retained == null) pendingBackdrop = ui.appearance.backdrops.attachPage(cover, ui.colors)
            else ui.appearance.backdrops.bindPage(retained, ui.colors)
        }
        if (pendingZoomPercent != zoomPercent || !text.contentEquals(cover.text)) {
            pendingZoomPercent = zoomPercent
            // Native text already includes the system font scale. Apply just the reader's content zoom.
            cover.text = if (zoomPercent == 100) text else SpannableString(text).apply {
                setSpan(RelativeSizeSpan(zoomPercent / 100f), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val nativeFeedback = viewAnimator.displayedChild == 1 ||
            viewAnimator.displayedChild == 0 && loadingIndicator?.visibility == VISIBLE
        showPendingCover(!nativeFeedback)
    }

    internal fun retirePendingBody() {
        val cover = pendingCover ?: return
        cover.visibility = GONE
        cover.setOnTouchListener(null)
        viewAnimator.importantForAccessibility = previousBodyAccessibility
        viewAnimator.descendantFocusability = previousBodyFocusability
        pendingCover = null
    }
    private var numericProgress: NativeDeterminateLinearProgress? = null
    private var numericFraction = 0f

    lateinit var messageHeaderView: MessageHeader

    private lateinit var containerView: ViewGroup
    private var downloadRemainderButton: View? = null
    private var downloadClickListener: OnClickListener? = null
    private lateinit var attachmentCallback: AttachmentViewCallback
    private lateinit var messageReaderViewModel: MessageReaderViewContract.ViewModel<Part>
    private var extraHeaderContainer: View? = null
    private var pendingPictureConsent = false
    private lateinit var headerFooter: ReaderHeaderFooter
    private data class ImageConsent(val body: MessageContainerView, val account: LegacyAccount)
    private var imageConsent: ImageConsent? = null
    internal var onImageConsentMenuChanged: (() -> Unit)? = null
    private val publishImageConsentMenu = Runnable { onImageConsentMenuChanged?.invoke() }

    private var loadFailurePane: View? = null
    private var remainderError: View? = null
    private var loadingFeedbackDeadline: Long? = null
    private var loadingIndicator: NativeIndeterminateProgressView? = null
    private val revealLoadingFeedback = Runnable {
        if (loadingFeedbackDeadline != null && canPresentLoadingFeedback()) {
            val indicator = loadingIndicator ?: (findViewById<ViewStub>(R.id.reader_loading_stub)
                .inflate() as NativeIndeterminateProgressView).also { loadingIndicator = it }
            indicator.visibility = VISIBLE
            showPendingCover(false)
        }
    }
    private var isShowingProgress = false
    private var showPicturesButtonClicked = false
    private var headerBinding = 0L
    private var pendingHeaderNames: PendingHeaderNames? = null
    private var headerNamesJob: Job? = null
    var renderPlainFormat = false

    internal var onDocumentReadyForDraw: (() -> Unit)? = null
    internal var onEmptyWindowFrame: (() -> Unit)? = null
    internal var onDocumentInvalidated: (() -> Unit)? = null
    internal var onBodyDrawn: (() -> Unit)? = null
    internal var isSelectedReader: () -> Boolean = { false }

    private var showAccountIndicator = false

    private var messageCryptoPresenter: MessageCryptoPresenter? = null

    public override fun onFinishInflate() {
        super.onFinishInflate()

        messageHeaderView = findViewById(R.id.header_container)
        headerFooter = findViewById<ReaderHeaderFooter>(R.id.reader_header_footer).apply {
            onOverflowPlacementChanged = {
                // An inert pending footer has no action to publish to the activity menu.
                if (imageConsent != null) refreshImageConsentMenu()
            }
        }
        layoutInflater = LayoutInflater.from(context)

        viewAnimator = findViewById(R.id.message_layout_animator)
        progressSlot = findViewById(R.id.message_progress)

        containerView = findViewById(R.id.message_container)

        renderPlainFormat = visualSettingsPrefManager.getConfig().bodyContentType == BodyContentType.TEXT_PLAIN

        hideHeaderView()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindNativePalette()
        resumeReaderPresentation()
    }

    override fun onDetachedFromWindow() {
        pauseReaderPresentation()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindNativePalette()
    }

    private fun bindNativePalette() {
        val ui = context.reverbUiEnvironment()
        val retained = pageBackdrop
        if (retained == null) {
            pageBackdrop = ui.appearance.backdrops.attachPage(this, ui.colors)
        } else {
            ui.appearance.backdrops.bindPage(retained, ui.colors)
        }
        pendingBackdrop?.let { ui.appearance.backdrops.bindPage(it, ui.colors) }
        if (!::progressSlot.isInitialized) return
        progressEnvironment = ui
        numericProgress?.let { NativeForeground.bindProgress(it, ui.colors.pageControls) }
        bindNumericProgress()
        progressText?.bindNativeTextRole(NativeTextRole.CONTENT)
    }

    fun setShowAccountIndicator(showAccountIndicator: Boolean) {
        this.showAccountIndicator = showAccountIndicator
    }

    private fun refreshImageConsentMenu() {
        removeCallbacks(publishImageConsentMenu)
        post(publishImageConsentMenu)
    }

    internal fun imageConsentMenuOwner(): MessageContainerView? = imageConsent?.takeIf { consent ->
        headerFooter.isConsentInOverflow && hasDisplayedMessageBody() && canConsentToImages(consent)
    }?.body

    internal fun consentToImagesFromMenu(owner: MessageContainerView): Boolean {
        if (imageConsentMenuOwner() !== owner) return false
        return imageConsent?.let(::consentToImages) == true
    }

    private fun canConsentToImages(consent: ImageConsent): Boolean = imageConsent === consent &&
        !pendingPictureConsent && !showPicturesButtonClicked && isSelectedReader() &&
        containerView.getChildAt(0) === consent.body &&
        hasSameReaderAccount(consent.account, accountManager.findById(consent.account.id))

    private fun consentToImages(consent: ImageConsent): Boolean {
        if (!canConsentToImages(consent)) return false
        showPicturesButtonClicked = true
        contactImageGate.clear()
        consent.body.showPictures()
        hideShowPicturesButton()
        return true
    }

    private fun resetAndPrepareMessageView(messageViewInfo: MessageViewInfo) {
        hideContentActions()
        releaseMessageContent()
        setShowDownloadButton(messageViewInfo)
    }

    private fun hideContentActions(keepPendingImageConsent: Boolean = false) {
        if (!keepPendingImageConsent || !pendingPictureConsent) hideShowPicturesButton()
        messageHeaderView.hideAttachmentSummary()
    }

    fun releaseMessageContent() {
        stopLoadingFeedback()
        bindNumericProgress(terminal = true)
        clearLoadFailure()
        contactImageGate.clear()
        clearImageConsentMenuOwner()
        val content = containerView.getChildAt(0) as? MessageContainerView
        containerView.removeAllViews()
        content?.release()
    }

    internal fun allowsRemoteImagesForPrint(message: MessageViewInfo): Boolean =
        (containerView.getChildAt(0) as? MessageContainerView)?.allowsRemoteImagesForPrint(message) == true

    internal fun hasDisplayedMessageBody(): Boolean =
        viewAnimator.currentView === containerView && containerView.getChildAt(0) is MessageContainerView

    internal var readerQaTrace: ReaderOpenQaTrace.Trace? = null

    fun showMessage(account: LegacyAccount, messageViewInfo: MessageViewInfo) =
        showMessage(account, messageViewInfo, selectedRenderer = null)

    internal fun showMessage(
        account: LegacyAccount,
        messageViewInfo: MessageViewInfo,
        selectedRenderer: ((ReaderWebViewPool, Context) -> MessageWebView?)?,
    ) {
        val wasPendingConsent = pendingPictureConsent
        showPendingCover(true)
        resetAndPrepareMessageView(messageViewInfo)

        readerQaTrace?.mark("body-container-inflate-start")
        val view = layoutInflater.inflate(
            R.layout.message_container,
            containerView,
            false,
        ) as MessageContainerView
        try {
            view.mountRenderer(selectedRenderer)
        } catch (failure: RuntimeException) {
            view.release()
            throw failure
        }
        readerQaTrace?.mark("body-container-inflate-complete")
        containerView.addView(view)

        val hideUnsignedTextDivider = account.isOpenPgpHideSignOnly
        fun ownsBody() = viewAnimator.currentView === containerView && containerView.getChildAt(0) === view
        view.selectedForPresentation = { ownsBody() && isSelectedReader() }
        val bodySlot = findViewById<ViewGroup>(R.id.reader_body_slot)
        view.exposedForPresentation = {
            (0 until bodySlot.childCount).none { index ->
                val child = bodySlot.getChildAt(index)
                child !== viewAnimator && child.visibility == VISIBLE
            }
        }
        val viewport = findViewById<View>(R.id.message_scrollview)
        val viewportBounds = android.graphics.Rect()
        view.selectedWindowVisible = { viewport.isShown && viewport.getGlobalVisibleRect(viewportBounds) }
        view.onEmptyWindowFrame = { if (ownsBody() && isSelectedReader()) onEmptyWindowFrame?.invoke() }
        view.onDocumentInvalidated = { onDocumentInvalidated?.invoke() }
        val trace = readerQaTrace
        view.onDocumentReadyForDraw = {
            if (ownsBody()) {
                val coverWasVisible = trace != null && pendingCover?.visibility == VISIBLE
                onDocumentReadyForDraw?.invoke()
                retirePendingBody()
                trace?.mark(if (coverWasVisible) "selected-cover-retired" else "selected-cover-already-hidden")
            }
        }
        view.onBodyDrawn = { if (ownsBody()) onBodyDrawn?.invoke() }
        view.readerQaTrace = trace
        view.displayMessageViewContainer(
            messageViewInfo,
            renderPlainFormat,
            allowRemotePictures = {
                showPicturesButtonClicked || account.showPictures == ShowPictures.ALWAYS
            },
            hideUnsignedTextDivider,
            attachmentCallback,
            messageReaderViewModel,
        )

        if (view.hasHiddenExternalImages && !showPicturesButtonClicked) {
            val contactBased = account.showPictures == ShowPictures.ONLY_FROM_CONTACTS
            imageConsent = ImageConsent(view, account)
            showShowPicturesButton()
            refreshImageConsentMenu()
            if (contactBased) {
                deferContactPictures(account, messageViewInfo.message, view, wasPendingConsent)
            }
        } else {
            hideShowPicturesButton()
        }

        // Give WebView layout and drawing time while the document and its resources are loading.
        showContent()
        updateAttachmentSummary(messageViewInfo)
    }

    private fun updateAttachmentSummary(messageViewInfo: MessageViewInfo) {
        val nonInlineAttachments = messageViewInfo.attachments
            ?.filter { !it.inlineAttachment }
            .orEmpty()

        val extraNonInlineAttachments = messageViewInfo.extraAttachments
            ?.filter { !it.inlineAttachment }
            .orEmpty()

        val allAttachments = nonInlineAttachments + extraNonInlineAttachments

        if (allAttachments.isEmpty()) {
            messageHeaderView.hideAttachmentSummary()
            return
        }

        val count = allAttachments.size
        val totalSize = allAttachments.sumOf { it.size.coerceAtLeast(0) }
        val sizeFormatter = SizeFormatter(context.resources)
        val sizeText = sizeFormatter.formatSize(totalSize)

        val summaryText: String
        val viewButtonText: String

        if (count == 1) {
            val fileName = allAttachments[0].displayName
            summaryText = context.getString(R.string.message_view_single_attachment_summary, fileName, sizeText)
            viewButtonText = context.getString(R.string.message_view_attachments_view)
        } else {
            summaryText = context.resources.getQuantityString(
                R.plurals.message_view_attachment_summary,
                count,
                count,
                sizeText,
            )
            viewButtonText = context.getString(R.string.message_view_attachments_view_all)
        }

        messageHeaderView.setAttachmentSummary(summaryText, viewButtonText)
    }

    fun showMessageEncryptedButIncomplete(messageViewInfo: MessageViewInfo, providerIcon: Drawable?) {
        retirePendingBody()
        resetAndPrepareMessageView(messageViewInfo)
        val view = layoutInflater.inflate(R.layout.message_content_crypto_incomplete, containerView, false)
        setCryptoProviderIcon(providerIcon, view)
        containerView.addView(view)
        showContent()
    }

    fun showMessageCryptoErrorView(messageViewInfo: MessageViewInfo, providerIcon: Drawable?) {
        retirePendingBody()
        resetAndPrepareMessageView(messageViewInfo)
        val view = layoutInflater.inflate(R.layout.message_content_crypto_error, containerView, false)
        setCryptoProviderIcon(providerIcon, view)
        val cryptoErrorText = view.findViewById<NativeXmlTextView>(R.id.crypto_error_text)
        val openPgpError = messageViewInfo.cryptoResultAnnotation.openPgpError
        if (openPgpError != null) {
            val errorText = openPgpError.message
            cryptoErrorText.text = errorText
        }

        containerView.addView(view)
        showContent()
    }

    fun showMessageCryptoCancelledView(messageViewInfo: MessageViewInfo, providerIcon: Drawable?) {
        retirePendingBody()
        resetAndPrepareMessageView(messageViewInfo)
        val view = layoutInflater.inflate(R.layout.message_content_crypto_cancelled, containerView, false)
        setCryptoProviderIcon(providerIcon, view)

        view.findViewById<View>(R.id.crypto_cancelled_retry)
            .setOnClickListener { messageCryptoPresenter?.onClickRetryCryptoOperation() }

        containerView.addView(view)
        showContent()
    }

    fun showCryptoProviderNotConfigured(messageViewInfo: MessageViewInfo) {
        retirePendingBody()
        resetAndPrepareMessageView(messageViewInfo)
        val view = layoutInflater.inflate(R.layout.message_content_crypto_no_provider, containerView, false)

        view.findViewById<View>(R.id.crypto_settings)
            .setOnClickListener { messageCryptoPresenter?.onClickConfigureProvider() }

        containerView.addView(view)
        showContent()
    }

    private fun setCryptoProviderIcon(openPgpApiProviderIcon: Drawable?, view: View) {
        val cryptoProviderIcon = view.findViewById<ImageView>(R.id.crypto_error_icon)
        if (openPgpApiProviderIcon != null) {
            cryptoProviderIcon.setImageDrawable(openPgpApiProviderIcon)
        } else {
            cryptoProviderIcon.setImageResource(R.drawable.status_lock_error)
            cryptoProviderIcon.setColorFilter(ThemeUtils.getStyledColor(context, R.attr.openpgp_red))
        }
    }

    fun setHeaders(message: Message?, account: LegacyAccount?, showStar: Boolean) {
        clearHeaderContactNames()
        val lookup = messageHeaderView.populate(message, account, showStar, showAccountIndicator)
        if (lookup != null && account != null) {
            pendingHeaderNames = PendingHeaderNames(account, lookup)
        }
        messageHeaderView.visibility = VISIBLE
        resolveHeaderContactNames()
    }

    private fun resolveHeaderContactNames() {
        val request = pendingHeaderNames ?: return
        if (!isAttachedToWindow || !isSelectedReader() || !messageHeaderView.allowsContactNames() ||
            headerNamesJob?.isActive == true
        ) {
            return
        }
        val lifecycleOwner = findViewTreeLifecycleOwner() ?: return
        val binding = headerBinding
        headerNamesJob = lifecycleOwner.lifecycleScope.launch {
            val names = withContext(Dispatchers.IO) {
                try {
                    if (contactPermissionResolver.hasContactPermission()) request.lookup.get() else null
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: RuntimeException) {
                    null
                }
            }
            if (binding != headerBinding || !isAttachedToWindow || !isSelectedReader()) return@launch
            pendingHeaderNames = null
            if (names != null && contactPermissionResolver.hasContactPermission() &&
                allowsReaderContactNames(
                    bound = request.account,
                    current = accountManager.findById(request.account.id),
                    isSelectedReader = isSelectedReader(),
                    contactNamesEnabled = messageHeaderView.allowsContactNames(),
                )
            ) {
                messageHeaderView.bindNames(names)
            }
        }
    }

    internal fun clearHeaderContactNames() {
        headerBinding++
        headerNamesJob?.cancel()
        headerNamesJob = null
        pendingHeaderNames = null
    }

    fun setSubject(subject: String) {
        messageHeaderView.setSubject(subject)
    }

    fun setOnToggleFlagClickListener(listener: OnClickListener?) {
        messageHeaderView.setOnFlagListener(listener)
    }

    fun setMessageHeaderClickListener(listener: MessageHeaderClickListener?) {
        messageHeaderView.setMessageHeaderClickListener(listener)
    }

    private fun hideHeaderView() {
        messageHeaderView.visibility = GONE
    }

    fun setOnDownloadButtonClickListener(listener: OnClickListener?) {
        downloadClickListener = listener
        downloadRemainderButton?.setOnClickListener(listener)
    }

    fun setAttachmentCallback(callback: AttachmentViewCallback) {
        attachmentCallback = callback
    }

    fun setMessageReaderViewModel(viewModel: MessageReaderViewContract.ViewModel<Part>) {
        this.messageReaderViewModel = viewModel
    }

    fun setMessageCryptoPresenter(messageCryptoPresenter: MessageCryptoPresenter?) {
        this.messageCryptoPresenter = messageCryptoPresenter
    }

    fun enableDownloadButton() {
        downloadRemainderButton?.isEnabled = true
    }

    fun disableDownloadButton() {
        clearRemainderError()
        downloadRemainderButton?.isEnabled = false
    }

    private fun setShowDownloadButton(messageViewInfo: MessageViewInfo) {
        if (messageViewInfo.isMessageIncomplete) {
            val button = downloadRemainderButton ?: findViewById<ViewStub>(R.id.reader_download_remainder_stub)
                .inflate().also {
                    it.setOnClickListener(downloadClickListener)
                    downloadRemainderButton = it
                }
            button.isEnabled = true
            button.visibility = VISIBLE
        } else {
            downloadRemainderButton?.visibility = GONE
        }
    }

    internal fun presentPendingImageConsent(hasExternalImages: Boolean, showPictures: ShowPictures) {
        // Contact-based accounts start blocked. Selection alone owns the later contact lookup.
        if (hasExternalImages && showPictures != ShowPictures.ALWAYS && !showPicturesButtonClicked && !renderPlainFormat) {
            showShowPicturesButton(pending = true)
        } else {
            retirePendingImageConsent()
        }
    }

    internal fun retirePendingImageConsent() {
        if (pendingPictureConsent) hideShowPicturesButton()
    }

    private fun showShowPicturesButton(pending: Boolean = false) {
        val header = extraHeaderContainer ?: findViewById<ViewStub>(R.id.reader_show_pictures_stub)
            .inflate().also {
                it.findViewById<View>(R.id.show_pictures).setOnClickListener {
                    if (headerFooter.isConsentInOverflow) return@setOnClickListener
                    imageConsent?.let(::consentToImages)
                }
                extraHeaderContainer = it
            }
        pendingPictureConsent = pending
        header.findViewById<View>(R.id.show_pictures).apply {
            isEnabled = !pending
            isClickable = !pending
            importantForAccessibility = if (pending) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        headerFooter.placeConsent(VISIBLE)
    }

    private fun hideShowPicturesButton(keepInlineSlot: Boolean = false) {
        if (extraHeaderContainer != null) headerFooter.placeConsent(if (keepInlineSlot) INVISIBLE else GONE)
        pendingPictureConsent = false
        clearImageConsentMenuOwner()
    }

    private fun clearImageConsentMenuOwner() {
        if (imageConsent == null) return
        imageConsent = null
        refreshImageConsentMenu()
    }

    private fun deferContactPictures(
        account: LegacyAccount,
        message: Message,
        container: MessageContainerView,
        wasPendingConsent: Boolean,
    ) {
        val sender = getSenderEmailAddress(message) ?: return
        contactImageGate.defer(
            lookup = {
                contactPermissionResolver.hasContactPermission() && contactRepository.hasContactFor(sender)
            },
            isCurrent = {
                isAttachedToWindow && isSelectedReader() && !showPicturesButtonClicked &&
                    containerView.getChildAt(0) === container
            },
            canAllow = {
                contactPermissionResolver.hasContactPermission() &&
                    allowsAutomaticContactImages(account, accountManager.findById(account.id))
            },
            allow = {
                container.showPictures()
                val keepInlineSlot = wasPendingConsent &&
                    headerFooter.isConsentInline
                hideShowPicturesButton(keepInlineSlot)
            },
        )
        resolveContactPictures()
    }

    internal fun resumeReaderPresentation() {
        (containerView.getChildAt(0) as? MessageContainerView)?.resumeFrame()
        scheduleLoadingFeedback()
        resolveContactPictures()
        resolveHeaderContactNames()
    }

    private fun resolveContactPictures() {
        val lifecycle = findViewTreeLifecycleOwner() ?: return
        contactImageGate.resolve(lifecycle.lifecycleScope)
    }

    internal fun pauseSelectedFrame() {
        (containerView.getChildAt(0) as? MessageContainerView)?.pauseFrame()
    }

    internal fun pauseReaderPresentation() {
        pauseSelectedFrame()
        hideLoadingFeedback()
        bindNumericProgress(terminal = true)
        contactImageGate.pause()
        headerNamesJob?.cancel()
        headerNamesJob = null
    }

    private fun getSenderEmailAddress(message: Message): EmailAddress? {
        val from = message.from
        return if (from == null || from.isEmpty()) {
            null
        } else {
            from[0].address.toEmailAddressOrNull()
        }
    }

    private fun showContent() {
        stopLoadingFeedback()
        viewAnimator.displayedChild = 2
    }

    internal fun showLoadFailure(reason: Int, retry: () -> Unit) {
        releaseMessageContent()
        clearHeaderContactNames()
        hideHeaderView()
        hideContentActions()
        downloadRemainderButton?.visibility = GONE
        val pane = LayoutInflater.from(context).inflate(R.layout.reader_load_failure, viewAnimator, false)
        pane.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message).setText(reason)
        val button = pane.findViewById<View>(R.id.reader_load_failure_retry)
        button.setOnClickListener {
            if (viewAnimator.currentView === pane && loadFailurePane === pane && isSelectedReader()) retry()
        }
        viewAnimator.addView(pane)
        loadFailurePane = pane
        viewAnimator.displayedChild = viewAnimator.indexOfChild(pane)
    }

    internal fun showRemainderFailure(reason: Int) {
        showContent()
        isShowingProgress = false
        clearRemainderError()
        val column = viewAnimator.parent as ViewGroup
        val pane = LayoutInflater.from(context).inflate(R.layout.reader_load_failure, column, false)
        pane.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message).setText(reason)
        pane.findViewById<View>(R.id.reader_load_failure_retry).visibility = GONE
        column.addView(pane, column.indexOfChild(viewAnimator) + 1)
        remainderError = pane
        enableDownloadButton()
    }

    private fun clearRemainderError() {
        remainderError?.let { (it.parent as? ViewGroup)?.removeView(it) }
        remainderError = null
    }

    private fun clearLoadFailure() {
        clearRemainderError()
        val pane = loadFailurePane ?: return
        loadFailurePane = null
        pane.findViewById<View>(R.id.reader_load_failure_retry).setOnClickListener(null)
        viewAnimator.removeView(pane)
    }

    @JvmOverloads
    fun setToLoadingState(keepPendingImageConsent: Boolean = false) {
        clearLoadFailure()
        contactImageGate.clear()
        hideContentActions(keepPendingImageConsent)
        viewAnimator.displayedChild = 0
        showPendingCover(loadingIndicator?.visibility != VISIBLE)
        numericFraction = 0f
        bindNumericProgress(terminal = true)
        isShowingProgress = false
        beginLoadingFeedback()
    }

    internal fun beginLoadingFeedback() {
        // A header can arrive while the same load is still waiting for its body.
        if (loadingFeedbackDeadline == null) {
            loadingFeedbackDeadline = SystemClock.uptimeMillis() + LOADING_INDICATOR_DELAY
        }
        scheduleLoadingFeedback()
    }

    internal fun canShowLoadingProgress(): Boolean {
        val deadline = loadingFeedbackDeadline ?: return false
        return isAttachedToWindow && isSelectedReader() && SystemClock.uptimeMillis() >= deadline
    }

    private fun scheduleLoadingFeedback() {
        val deadline = loadingFeedbackDeadline ?: return
        if (!canPresentLoadingFeedback() || loadingIndicator?.visibility == VISIBLE) return
        removeCallbacks(revealLoadingFeedback)
        postDelayed(revealLoadingFeedback, (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L))
    }

    private fun canPresentLoadingFeedback(): Boolean =
        isAttachedToWindow && isSelectedReader() && viewAnimator.displayedChild == 0

    private fun hideLoadingFeedback() {
        removeCallbacks(revealLoadingFeedback)
        val wasVisible = loadingIndicator?.visibility == VISIBLE
        loadingIndicator?.visibility = GONE
        if (wasVisible && viewAnimator.displayedChild == 0) showPendingCover(true)
    }

    private fun stopLoadingFeedback() {
        if (loadingFeedbackDeadline == null) return
        loadingFeedbackDeadline = null
        hideLoadingFeedback()
    }

    fun setLoadingProgress(progress: Int, max: Int) {
        if (loadFailurePane != null || remainderError != null || max <= 0) return
        hideLoadingFeedback()
        if (!isShowingProgress) {
            mountNumericProgress()
            viewAnimator.displayedChild = 1
            isShowingProgress = true
        }
        showPendingCover(false)
        numericFraction = progress.coerceIn(0, max) / max.toFloat()
        bindNumericProgress()
    }

    private fun mountNumericProgress() {
        if (numericProgress != null) return
        if (!::progressEnvironment.isInitialized) progressEnvironment = context.reverbUiEnvironment()
        val ui = progressEnvironment
        if (progressText == null) {
            val stub = findViewById<ViewStub>(R.id.reader_numeric_progress_label_stub)
            progressText = (stub.inflate() as NativeXmlTextView).apply { bindNativeTextRole(NativeTextRole.CONTENT) }
        }
        val indicator = NativeDeterminateLinearProgress(
            context, ui.colors.primary, ui.colors.outline, ui.textDensity.density,
        )
        numericProgress = indicator
        NativeForeground.bindProgress(indicator, ui.colors.pageControls)
        progressSlot.addView(
            indicator,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL),
        )
        bindNumericProgress(terminal = true)
    }

    private fun bindNumericProgress(terminal: Boolean = false) {
        val indicator = numericProgress ?: return
        val ui = progressEnvironment
        indicator.bind(
            numericFraction, ui.colors.primary, ui.colors.outline, ui.textDensity.density,
            operationId = 0L, terminal = terminal,
        )
    }

    public override fun onSaveInstanceState(): Parcelable {
        val superState = super.onSaveInstanceState()
        val savedState = SavedState(superState)
        savedState.showPicturesButtonClicked = showPicturesButtonClicked
        return savedState
    }

    public override fun onRestoreInstanceState(state: Parcelable) {
        val savedState = state as SavedState
        super.onRestoreInstanceState(savedState.superState)
        showPicturesButtonClicked = savedState.showPicturesButtonClicked
    }

    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        val messageContainerViewCandidate = containerView.getChildAt(0)
        if (messageContainerViewCandidate is MessageContainerView) {
            messageContainerViewCandidate.refreshAttachmentThumbnail(attachment)
        }
    }

    private class PendingHeaderNames(val account: LegacyAccount, val lookup: Supplier<ReaderHeaderNames>)

    private class SavedState : BaseSavedState {
        var showPicturesButtonClicked = false

        constructor(superState: Parcelable?) : super(superState)

        private constructor(`in`: Parcel) : super(`in`) {
            showPicturesButtonClicked = `in`.readInt() != 0
        }

        override fun writeToParcel(out: Parcel, flags: Int) {
            super.writeToParcel(out, flags)
            out.writeInt(if (showPicturesButtonClicked) 1 else 0)
        }

        companion object {
            @JvmField
            val CREATOR: Parcelable.Creator<SavedState?> = object : Parcelable.Creator<SavedState?> {
                override fun createFromParcel(`in`: Parcel): SavedState {
                    return SavedState(`in`)
                }

                override fun newArray(size: Int): Array<SavedState?> {
                    return arrayOfNulls(size)
                }
            }
        }
    }
}
