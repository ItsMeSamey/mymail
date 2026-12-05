package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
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
import android.widget.ProgressBar
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.core.android.common.contact.ContactPermissionResolver
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.MessageHeader
import app.smallthings.email.legacy.view.ThemeUtils
import app.smallthings.email.legacy.view.ToolableViewAnimator
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.base.loader.LOADING_INDICATOR_DELAY
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import org.smallthingz.ui.NativeTextInk
import org.smallthingz.ui.NativeSurfaceMaterial
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import app.smallthings.email.core.preference.BodyContentType
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import java.util.function.Supplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.roundToInt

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
    private lateinit var bodyCover: TextView
    private var pendingCover: View? = null
    private var attachmentSummaryInHeader = true
    private var attachmentSummaryInfo: MessageViewInfo? = null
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

    internal fun presentPendingBody() {
        if (pendingCover == null) {
            val cover = bodyCover
            pendingCover = cover
            previousBodyAccessibility = viewAnimator.importantForAccessibility
            previousBodyFocusability = viewAnimator.descendantFocusability
            // The surrounding scroll view and pager can still intercept a drag.
            cover.setOnTouchListener { _, _ -> true }
            // An unattached page binds both surfaces from its window palette on attachment.
            if (isAttachedToWindow) cover.bindReaderPageBackground()
        }
        val nativeFeedback = viewAnimator.displayedChild == 1 ||
            viewAnimator.displayedChild == 0 && loadingIndicator?.visibility == VISIBLE
        showPendingCover(!nativeFeedback)
    }

    internal fun restorePendingBodyCover() {
        if (pendingCover?.visibility == INVISIBLE) showPendingCover(true)
    }

    internal fun retirePendingBody() {
        val cover = pendingCover ?: return
        cover.visibility = GONE
        cover.setOnTouchListener(null)
        viewAnimator.importantForAccessibility = previousBodyAccessibility
        viewAnimator.descendantFocusability = previousBodyFocusability
        pendingCover = null
    }
    private var numericProgress: ProgressBar? = null
    private var progressMotion: ObjectAnimator? = null
    private var numericFraction = 0f

    lateinit var messageHeaderView: MessageHeader

    private lateinit var containerView: ViewGroup
    private var earlyPress: PressedReaderDocument? = null
    internal fun preparedParent(press: PressedReaderDocument): MessageContainerView? =
        if (earlyPress === press) containerView.getChildAt(0) as? MessageContainerView else null

    internal fun preparePressedLayout(
        press: PressedReaderDocument, message: LocalMessage,
        account: LegacyAccount, currentAccount: (PreparedReaderImagePolicy) -> LegacyAccount?,
    ): Boolean {
        if (!isSelectedReader() || !isAttachedToWindow || !hasWindowFocus() || renderPlainFormat ||
            pendingCover?.visibility != VISIBLE || viewAnimator.displayedChild != 0 ||
            containerView.childCount != 0 || earlyPress != null) return false
        return press.prepareSelectedLayout(layoutInflater.context, windowToken, message, account, currentAccount, build = { pendingCommit ->
            if (pendingCommit) readerQaTrace?.mark("selected-press-inflight-layout-admitted")
            readerQaTrace?.mark("selected-press-early-inflate-start")
            val body = layoutInflater.inflate(R.layout.message_container, containerView, false) as MessageContainerView
            readerQaTrace?.mark("selected-press-early-inflate-complete")
            earlyPress = press
            containerView.addView(body)
            containerView.visibility = INVISIBLE
            body
        }, laidOut = {
            if (earlyPress === press) readerQaTrace?.mark("selected-press-final-parent-laid-out")
        }, retired = { body ->
            if (earlyPress === press) {
                earlyPress = null
                containerView.removeView(body)
                if (viewAnimator.currentView !== containerView) containerView.visibility = GONE
            }
        })
    }
    private var downloadRemainderButton: View? = null
    private var downloadClickListener: OnClickListener? = null
    private lateinit var attachmentCallback: AttachmentViewCallback
    private lateinit var messageReaderViewModel: MessageReaderViewContract.ViewModel<Part>
    private var pendingPictureConsent = false
    private class HeaderBody(val view: MessageContainerView, val account: LegacyAccount)
    private var headerBody: HeaderBody? = null
    private var actionsPaused = true
    private var bindingHeaderBody = false
    private var headerActionOwner: LocalMessage? = null
    private data class HeaderBinding(
        val owner: LocalMessage?,
        val replies: List<ReplyAction>,
    )
    private var actionBinding: HeaderBinding? = null
    private data class ImageBinding(val body: HeaderBody?, val consent: ImageConsent?, val show: Boolean, val showing: Boolean = false)
    private var imageBinding: ImageBinding? = null
    private val headerAccountDispatcher = Dispatchers.IO
    private val headerCommands = mutableMapOf<Any, Job>()

    private fun cancelHeaderCommands() {
        if (headerCommands.isEmpty()) return
        val jobs = headerCommands.values.toList()
        headerCommands.clear()
        jobs.forEach { it.cancel() }
    }

    private fun validateHeaderCommand(
        key: Any,
        body: HeaderBody,
        ownsAction: () -> Boolean,
        activate: () -> Unit,
    ): Boolean {
        if (!ownsHeaderBody(body) || !ownsAction()) return false
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return false
        if (headerCommands[key]?.isActive == true) return true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                var retryDelay = 16L
                while (ownsHeaderBody(body) && ownsAction()) {
                    val matches = withContext(headerAccountDispatcher) {
                        try {
                            hasSameReaderAccount(body.account, accountManager.findById(body.account.id))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: RuntimeException) {
                            false
                        }
                    }
                    if (!matches || !ownsHeaderBody(body) || !ownsAction()) return@launch

                    // Publication can change between the IO read and this main turn. A contended
                    // nonblocking read cannot authorize the action or definitively reject it.
                    val published = accountManager.tryGetLoadedAccount(body.account.id)
                    if (published != null) {
                        if (hasSameReaderAccount(body.account, published)) activate()
                        return@launch
                    }
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(250L)
                }
            } finally {
                if (headerCommands[key] === coroutineContext[Job]) headerCommands.remove(key)
            }
        }
        headerCommands[key] = job
        return job.start()
    }
    internal var onHeaderAction: ((LocalMessage, View) -> Unit)? = null

    internal fun setReaderHeaderActionOwner(owner: LocalMessage?) {
        headerActionOwner = owner
        refreshHeaderActions()
    }

    private class FirstGeometryTrace(
        private val trace: ReaderOpenQaTrace.Trace,
        val isActive: () -> Boolean,
        val stillSelected: () -> Boolean,
    ) {
        var measured = false
        var laidOut = false
        // A failed QA observer must not prevent or replace a real view callback.
        private var observerFailed = false

        fun mark(phase: String) {
            if (observerFailed) return
            try {
                trace.mark(phase)
            } catch (_: Exception) {
                observerFailed = true
            } catch (_: AssertionError) {
                observerFailed = true
            }
        }
    }

    private var firstGeometryTrace: FirstGeometryTrace? = null

    internal fun traceFirstGeometry(
        trace: ReaderOpenQaTrace.Trace,
        isActive: () -> Boolean,
        stillSelected: () -> Boolean,
    ) {
        firstGeometryTrace = FirstGeometryTrace(trace, isActive, stillSelected)
    }

    internal fun clearFirstGeometryTrace() {
        firstGeometryTrace = null
    }

    private fun selectedFirstGeometryTrace(): FirstGeometryTrace? {
        val geometry = firstGeometryTrace ?: return null
        if (!geometry.stillSelected()) {
            clearFirstGeometryTrace()
            return null
        }
        return geometry.takeIf { it.isActive() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val geometry = selectedFirstGeometryTrace()
        if (geometry == null || geometry.measured) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        geometry.measured = true
        if (geometry.laidOut) clearFirstGeometryTrace()
        geometry.geometryPhase("selected-first-measure-start", "selected-first-measure-complete") {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val geometry = selectedFirstGeometryTrace()
        if (geometry == null || geometry.laidOut) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        geometry.laidOut = true
        if (geometry.measured) clearFirstGeometryTrace()
        geometry.geometryPhase("selected-first-layout-start", "selected-first-layout-complete") {
            super.onLayout(changed, left, top, right, bottom)
        }
    }

    private inline fun <T> FirstGeometryTrace?.geometryPhase(start: String, end: String, block: () -> T): T {
        this?.mark(start)
        try {
            return block()
        } finally {
            this?.mark(end)
        }
    }

    private fun ownsHeaderBody(body: HeaderBody): Boolean = !actionsPaused && isAttachedToWindow &&
        isSelectedReader() && !pendingPictureConsent && headerBody === body && hasDisplayedMessageBody() &&
        containerView.getChildAt(0) === body.view

    private fun refreshHeaderActions() {
        if (bindingHeaderBody) return
        val row = findViewById<ReaderHeaderActions>(R.id.reader_header_actions) ?: return
        val owner = headerActionOwner?.takeIf { !actionsPaused && isAttachedToWindow && isSelectedReader() }
        val body = headerBody?.takeIf(::ownsHeaderBody)
        val consent = imageConsent
        val replies = if (owner == null) emptyList() else messageHeaderView.readerReplyActions()
        val binding = HeaderBinding(owner, replies)
        if (actionBinding?.owner !== owner || actionBinding != binding) {
            actionBinding = binding
            row.bindMessages(owner != null, replies) { anchor ->
                if (actionBinding === binding && owner != null && headerActionOwner === owner &&
                    anchor.isEnabled && isSelectedReader() && !actionsPaused
                ) {
                    onHeaderAction?.invoke(owner, anchor)
                }
            }
        }
        val images = ImageBinding(body, consent, pendingPictureConsent || consent != null, consent?.body?.showingRemoteImages == true)
        if (imageBinding == images) return
        val sameBody = body != null && imageBinding?.body === body
        imageBinding = images
        cancelHeaderCommands()
        row.bindImages(
            show = images.show,
            enabled = body != null && consent?.body === body.view,
            showing = images.showing,
            sameBody = sameBody,
        ) { anchor ->
            if (body != null && consent != null) {
                validateHeaderCommand(anchor, body, ownsAction = { imageBinding === images && ownsImageConsent(consent) }) {
                    toggleValidatedImages(consent, images.showing)
                }
            }
        }
    }

    private data class ImageConsent(val body: MessageContainerView, val account: LegacyAccount)
    private var imageConsent: ImageConsent? = null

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
    private var remoteImageOverride: Boolean? = null
    private var headerBinding = 0L
    private var pendingHeaderNames: PendingHeaderNames? = null
    private var headerNamesJob: Job? = null
    internal var originalColors = false
    internal var readableOnly = false

    internal fun colorMenuOwner(): MessageContainerView? =
        if (::containerView.isInitialized && viewAnimator.currentView === containerView) {
            (containerView.getChildAt(0) as? MessageContainerView)?.takeIf { it.canChangeColors() }
        } else null
    var renderPlainFormat = false

    internal var onDocumentReadyForDraw: (() -> Unit)? = null
    internal var onDocumentLoadFailed: ((MessageViewInfo) -> Unit)? = null
    internal var onEmptyWindowFrame: ((MessageViewInfo) -> Unit)? = null
    internal var onDocumentInvalidated: (() -> Unit)? = null
    internal var onBodyDrawn: (() -> Unit)? = null
    internal var isSelectedReader: () -> Boolean = { false }
    internal var ownsRegisteredReaderPage: () -> Boolean = { false }

    private var showAccountIndicator = false

    private var messageCryptoPresenter: MessageCryptoPresenter? = null

    public override fun onFinishInflate() {
        super.onFinishInflate()

        // ReaderHeaderActions has already inflated and styled its initial disabled controls.
        actionBinding = HeaderBinding(null, emptyList())
        imageBinding = ImageBinding(null, null, false)
        messageHeaderView = findViewById(R.id.header_container)
        layoutInflater = LayoutInflater.from(context)

        bodyCover = findViewById(R.id.reader_pending_body_cover)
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
        clearFirstGeometryTrace()
        pauseReaderPresentation()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        earlyPress?.close()
        actionBinding = null
        imageBinding = null
        refreshHeaderActions()
        bindNativePalette()
    }

    private fun bindNativePalette() {
        val dark = context.nativeThemeIsDark()
        val fill = NativeSurfaceMaterial.pageColor(context, dark)
        bindReaderPageBackground(dark, fill)
        pendingCover?.bindReaderPageBackground(dark, fill)
        numericProgress?.let(::bindProgressPalette)
        progressText?.bindNativeTextRole(NativeTextInk.CONTENT)
    }

    private fun bindProgressPalette(indicator: ProgressBar) {
        val colors = context.nativeSemanticPalette()
        indicator.progressTintList = ColorStateList.valueOf(colors.primary)
        indicator.progressBackgroundTintList = ColorStateList.valueOf(colors.outline)
    }

    fun setShowAccountIndicator(showAccountIndicator: Boolean) {
        this.showAccountIndicator = showAccountIndicator
    }

    private fun ownsImageConsent(consent: ImageConsent): Boolean = imageConsent === consent &&
        !pendingPictureConsent && isSelectedReader() && !consent.body.readableOnly && consent.body.containsRemoteImages &&
        containerView.getChildAt(0) === consent.body

    private fun toggleValidatedImages(consent: ImageConsent, showing: Boolean): Boolean {
        if (!ownsImageConsent(consent)) return false
        if (consent.body.showingRemoteImages != showing) return false
        remoteImageOverride = !showing
        contactImageGate.clear()
        if (showing) consent.body.hidePictures() else consent.body.showPictures()
        refreshHeaderActions()
        return true
    }

    private fun resetAndPrepareMessageView(messageViewInfo: MessageViewInfo, keep: MessageContainerView? = null) {
        hideContentActions()
        releaseMessageContent(keep)
        setShowDownloadButton(messageViewInfo)
    }

    private fun hideContentActions(keepPendingImageConsent: Boolean = false) {
        if (!keepPendingImageConsent || !pendingPictureConsent) hideShowPicturesButton()
        attachmentSummaryInfo = null
        messageHeaderView.hideAttachmentSummary()
    }

    fun releaseMessageContent() = releaseMessageContent(null)

    private fun releaseMessageContent(keep: MessageContainerView?) {
        // The summary owns the decoded body too; a fragment can retain this view after release.
        attachmentSummaryInfo = null
        if (keep == null) earlyPress?.close()
        headerBody = null
        cancelHeaderCommands()
        refreshHeaderActions()
        stopLoadingFeedback()
        bindNumericProgress(terminal = true)
        clearLoadFailure()
        contactImageGate.clear()
        imageConsent = null
        refreshHeaderActions()
        // Even an empty removeAllViews() requests a new layout before swipe renderer adoption.
        if (containerView.childCount == 0) return
        val content = containerView.getChildAt(0) as? MessageContainerView
        if (content == null || content !== keep) {
            containerView.removeAllViews()
            content?.release()
        }
    }

    internal fun allowsRemoteImagesForPrint(message: MessageViewInfo): Boolean =
        (containerView.getChildAt(0) as? MessageContainerView)?.allowsRemoteImagesForPrint(message) == true

    internal fun hasDisplayedMessageBody(): Boolean =
        viewAnimator.currentView === containerView && containerView.getChildAt(0) is MessageContainerView

    internal var readerQaTrace: ReaderOpenQaTrace.Trace? = null
    internal var takeSelectedTheme: ((MessageViewInfo) -> app.smallthings.email.legacy.view.NativeReaderProjection?)? = null


    fun showMessage(account: LegacyAccount, messageViewInfo: MessageViewInfo) =
        showMessage(account, messageViewInfo, selectedRenderer = null)

    internal fun showMessage(
        account: LegacyAccount,
        messageViewInfo: MessageViewInfo,
        earlyOwner: PressedReaderDocument? = null,
        readyNeighbor: app.smallthings.email.legacy.view.NativeReaderProjection? = null,
        selectedRenderer: ((ReaderBodyPool, Context) -> NativeMessageBodyView?)?,
    ) {
        // Reject the old owner before any renderer or hierarchy callback. Publish the new
        // physical buttons once this synchronous bind has either succeeded or unwound.
        val alreadyBinding = bindingHeaderBody
        bindingHeaderBody = true
        cancelHeaderCommands()
        headerBody = null
        try {
            bindMessageBody(account, messageViewInfo, earlyOwner, readyNeighbor, selectedRenderer)
        } finally {
            bindingHeaderBody = alreadyBinding
            refreshHeaderActions()
        }
    }

    private fun bindMessageBody(
        account: LegacyAccount,
        messageViewInfo: MessageViewInfo,
        earlyOwner: PressedReaderDocument?,
        readyNeighbor: app.smallthings.email.legacy.view.NativeReaderProjection?,
        selectedRenderer: ((ReaderBodyPool, Context) -> NativeMessageBodyView?)?,
    ) {
        showPendingCover(true)
        val prepared = if (earlyOwner != null && earlyPress === earlyOwner && isSelectedReader()) {
            containerView.getChildAt(0) as? MessageContainerView
        } else null
        resetAndPrepareMessageView(messageViewInfo, prepared)

        readerQaTrace?.mark("body-container-inflate-start")
        val view = prepared ?: layoutInflater.inflate(
            R.layout.message_container,
            containerView,
            false,
        ) as MessageContainerView
        try {
            view.mountRenderer(selectedRenderer)
        } catch (failure: RuntimeException) {
            earlyPress?.close()
            view.release()
            throw failure
        }
        readerQaTrace?.mark("body-container-inflate-complete")
        earlyPress = null
        if (view.parent !== containerView) containerView.addView(view)

        val hideUnsignedTextDivider = account.isOpenPgpHideSignOnly
        fun ownsBody() = viewAnimator.currentView === containerView && containerView.getChildAt(0) === view
        view.selectedForPresentation = { ownsBody() && isSelectedReader() }
        view.onDocumentLoadFailed = { onDocumentLoadFailed?.invoke(messageViewInfo) }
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
        view.onEmptyWindowFrame = { if (ownsBody() && isSelectedReader()) onEmptyWindowFrame?.invoke(messageViewInfo) }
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
        view.originalColors = originalColors
        view.readableOnly = readableOnly
        if (!renderPlainFormat && !readableOnly) {
            (takeSelectedTheme?.invoke(messageViewInfo) ?: readyNeighbor)?.let(view::seedSelectedTheme)
        }
        val startWhenShown = view.displayMessageViewContainer(
            messageViewInfo,
            renderPlainFormat,
            allowRemotePictures = {
                remoteImageOverride ?: (account.showPictures == ShowPictures.ALWAYS)
            },
            hideUnsignedTextDivider,
            attachmentCallback,
            messageReaderViewModel,
            canStartAfterShowing = {
                viewAnimator.displayedChild in 0..1 && containerView.getChildAt(0) === view &&
                    isShown && hasWindowFocus() && windowVisibility == VISIBLE && isSelectedReader() && ownsRegisteredReaderPage()
            },
        )

        fun updateImageConsent() {
            if (view.containsRemoteImages && !view.readableOnly) {
                val contactBased = account.showPictures == ShowPictures.ONLY_FROM_CONTACTS
                if (imageConsent?.body !== view) imageConsent = ImageConsent(view, account)
                showShowPicturesButton()
                if (contactBased && view.hasHiddenExternalImages && remoteImageOverride == null) {
                    deferContactPictures(account, messageViewInfo.message, view)
                }
            } else if (imageConsent?.body === view) {
                // A late image-plan refresh can arrive after automatic consent retired this action.
                // Only its current owner may change the placement reserved for the selected body.
                hideShowPicturesButton()
            }
        }
        view.onImageConsentChanged = { if (ownsBody() && isSelectedReader()) updateImageConsent() }
        updateImageConsent()

        // Lay out the selected document while its resources are loading.
        showContent()
        startWhenShown?.invoke()
        attachmentSummaryInfo = messageViewInfo
        bindAttachmentSummaryPlacement()
        headerBody = HeaderBody(view, account)
    }

    internal fun setAttachmentSummaryInHeader(show: Boolean) {
        if (attachmentSummaryInHeader == show) return
        attachmentSummaryInHeader = show
        bindAttachmentSummaryPlacement()
    }

    private fun bindAttachmentSummaryPlacement() {
        val info = attachmentSummaryInfo
        if (attachmentSummaryInHeader && info != null) {
            updateAttachmentSummary(info)
        } else {
            messageHeaderView.hideAttachmentSummary()
        }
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
        val lookup = messageHeaderView.populate(message, account, showStar, showAccountIndicator, isSelectedReader())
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

    fun setMessageHeaderClickListener(listener: MessageHeaderClickListener?) {
        messageHeaderView.setMessageHeaderClickListener(listener)
    }

    internal fun hideHeaderView() {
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
        if (hasExternalImages && showPictures != ShowPictures.ALWAYS && remoteImageOverride != true && !renderPlainFormat) {
            showShowPicturesButton(pending = true)
        } else {
            retirePendingImageConsent()
        }
    }

    internal fun retirePendingImageConsent() {
        if (pendingPictureConsent) hideShowPicturesButton()
    }

    private fun showShowPicturesButton(pending: Boolean = false) {
        pendingPictureConsent = pending
        refreshHeaderActions()
    }

    private fun hideShowPicturesButton() {
        pendingPictureConsent = false
        imageConsent = null
        refreshHeaderActions()
    }

    private fun deferContactPictures(
        account: LegacyAccount,
        message: Message,
        container: MessageContainerView,
    ) {
        val sender = getSenderEmailAddress(message) ?: return
        contactImageGate.defer(
            lookup = {
                contactPermissionResolver.hasContactPermission() && contactRepository.hasContactFor(sender)
            },
            isCurrent = {
                isAttachedToWindow && isSelectedReader() && remoteImageOverride == null &&
                    containerView.getChildAt(0) === container
            },
            canAllow = {
                contactPermissionResolver.hasContactPermission() &&
                    allowsAutomaticContactImages(account, accountManager.findById(account.id))
            },
            allow = {
                container.showPictures()
                refreshHeaderActions()
            },
        )
        resolveContactPictures()
    }

    internal fun resumeReaderPresentation() {
        actionsPaused = false
        refreshHeaderActions()
        if (::messageHeaderView.isInitialized) messageHeaderView.setSenderPhotoSelected(isSelectedReader())
        (containerView.getChildAt(0) as? MessageContainerView)?.let {
            it.resumeExtendedDocument()
            it.resumeFrame()
        }
        scheduleLoadingFeedback()
        resolveContactPictures()
        resolveHeaderContactNames()
    }

    private fun resolveContactPictures() {
        val lifecycle = findViewTreeLifecycleOwner() ?: return
        contactImageGate.resolve(lifecycle.lifecycleScope)
    }

    internal fun pauseSelectedFrame() {
        actionsPaused = true
        cancelHeaderCommands()
        refreshHeaderActions()
        if (::messageHeaderView.isInitialized) messageHeaderView.setSenderPhotoSelected(false)
        (containerView.getChildAt(0) as? MessageContainerView)?.let {
            it.pauseExtendedDocument()
            it.pauseFrame()
        }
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

    internal fun showLoadFailure(reason: Int, keepHeader: Boolean, retry: () -> Unit) {
        releaseMessageContent()
        clearHeaderContactNames()
        if (!keepHeader) hideHeaderView()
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
        val bodySlot = findViewById<View>(R.id.reader_body_slot)
        val column = bodySlot.parent as ViewGroup
        val pane = LayoutInflater.from(context).inflate(R.layout.reader_load_failure, column, false)
        pane.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message).setText(reason)
        pane.findViewById<View>(R.id.reader_load_failure_retry).visibility = GONE
        column.addView(pane, column.indexOfChild(bodySlot) + 1)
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
        refreshHeaderActions()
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
            earlyPress?.close()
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
        if (progressText == null) {
            val stub = findViewById<ViewStub>(R.id.reader_numeric_progress_label_stub)
            progressText = (stub.inflate() as NativeXmlTextView).apply { bindNativeTextRole(NativeTextInk.CONTENT) }
        }
        val indicator = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 10_000
        }
        numericProgress = indicator
        bindProgressPalette(indicator)
        progressSlot.addView(
            indicator,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL),
        )
        bindNumericProgress(terminal = true)
    }

    private fun bindNumericProgress(terminal: Boolean = false) {
        val indicator = numericProgress ?: return
        val target = (numericFraction * indicator.max).roundToInt()
        if (!terminal && target == indicator.progress) return
        val layer = (indicator.progressDrawable as? LayerDrawable)?.findDrawableByLayerId(android.R.id.progress)
        val previous = layer?.level
        progressMotion?.cancel()
        progressMotion = null
        // Keep the framework accessibility range authoritative while only the painted fill moves.
        indicator.setProgress(target, false)
        if (layer != null && previous != null) {
            val end = (numericFraction * 10_000).roundToInt()
            if (!terminal && indicator.isShown && ValueAnimator.areAnimatorsEnabled() && previous != end) {
                layer.level = previous
                progressMotion = ObjectAnimator.ofInt(layer, "level", previous, end).apply {
                    duration = 80L
                    start()
                }
            } else layer.level = end
        }
    }

    public override fun onSaveInstanceState(): Parcelable {
        val superState = super.onSaveInstanceState()
        val savedState = SavedState(superState)
        savedState.remoteImageOverride = remoteImageOverride
        return savedState
    }

    public override fun onRestoreInstanceState(state: Parcelable) {
        val savedState = state as SavedState
        super.onRestoreInstanceState(savedState.superState)
        remoteImageOverride = savedState.remoteImageOverride
    }

    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        val messageContainerViewCandidate = containerView.getChildAt(0)
        if (messageContainerViewCandidate is MessageContainerView) {
            messageContainerViewCandidate.refreshAttachmentThumbnail(attachment)
        }
    }

    private class PendingHeaderNames(val account: LegacyAccount, val lookup: Supplier<ReaderHeaderNames>)

    private class SavedState : BaseSavedState {
        var remoteImageOverride: Boolean? = null

        constructor(superState: Parcelable?) : super(superState)

        private constructor(`in`: Parcel) : super(`in`) {
            remoteImageOverride = when (`in`.readInt()) { 1 -> true; -1 -> false; else -> null }
        }

        override fun writeToParcel(out: Parcel, flags: Int) {
            super.writeToParcel(out, flags)
            out.writeInt(when (remoteImageOverride) { true -> 1; false -> -1; null -> 0 })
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
