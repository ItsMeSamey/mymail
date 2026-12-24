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
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus.Panel as CryptoPanel
import app.smallthings.email.legacy.ui.resolveColorAttribute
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
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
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
    private enum class Pictures { Forecast, Retire, Clear, Body, Toggle, Default }
    private var pictureState = 0
    private val pendingPictureConsent get() = (pictureState and 1) != 0
    private val hasManualChoice get() = (pictureState and 6) != 0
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
    // reader_session::loading_feedback wire; no pointers or view identity.
    private enum class Feedback { Begin, Schedule, Reveal, Pause, Stop, Reset, Remainder, Progress }
    private var loadingFeedback = 0L
    internal val loadingFeedbackDeadline get() = loadingFeedback ushr 20
    private var loadingIndicator: NativeIndeterminateProgressView? = null
    private val revealLoadingFeedback = Runnable { feedback(Feedback.Reveal) }
    private val headerNames = ReaderContactGate<ReaderHeaderNames>()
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
        val before = pictureState
        val plan = ReaderPresentation.headerImages(before, Pictures.Toggle.ordinal, showing, consent.body.showingRemoteImages, false)
        val effect = plan ushr 4
        if (effect != 5 && effect != 6) return false
        contactImageGate.clear()
        // Cancellation can synchronously rebind this view. Don't pass an old choice to its new document.
        if (!ownsImageConsent(consent) || consent.body.showingRemoteImages != showing || pictureState != before) return false
        pictureState = plan and 7
        if (effect == 6) consent.body.hidePictures() else consent.body.showPictures()
        refreshHeaderActions()
        return true
    }

    private fun resetAndPrepareMessageView(messageViewInfo: MessageViewInfo, keep: MessageContainerView? = null) {
        hideContentActions()
        releaseMessageContent(keep)
        setShowDownloadButton(messageViewInfo)
    }

    private fun hideContentActions(keepPendingImageConsent: Boolean = false) {
        pictures(Pictures.Clear, keepPendingImageConsent)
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
        feedback(Feedback.Stop)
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
                pictures(Pictures.Default, !hasManualChoice && account.showPictures == ShowPictures.ALWAYS) == 5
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
            val external = view.containsRemoteImages && !view.readableOnly
            if (!external && imageConsent?.body !== view) return
            val effect = pictures(Pictures.Body, external, imageConsent?.body === view,
                external && account.showPictures == ShowPictures.ONLY_FROM_CONTACTS)
            if (effect != 3 && effect != 4) return
            if (imageConsent?.body !== view) imageConsent = ImageConsent(view, account)
            refreshHeaderActions()
            if (effect == 4 && imageConsent?.body === view && view.hasHiddenExternalImages && !hasManualChoice) {
                deferContactPictures(account, messageViewInfo.message, view)
            }
        }
        view.onImageConsentChanged = { if (ownsBody() && isSelectedReader()) updateImageConsent() }
        updateImageConsent()

        // Lay out the selected document while its resources are loading.
        showContent()
        startWhenShown?.invoke()
        // A restored window may lack focus until after this pane becomes current.
        if (ownsBody()) view.resumeFrame()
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
        var name: String? = null
        var bytes = 0L
        val count = messageViewInfo.visibleAttachments { part, _, index ->
            if (index == 0) name = part.displayName
            bytes += part.size.coerceAtLeast(0)
        }
        if (count == 0) return messageHeaderView.hideAttachmentSummary()
        val size = SizeFormatter(resources).formatSize(bytes)
        val summary = if (count == 1) context.getString(R.string.message_view_single_attachment_summary, name, size)
            else resources.getQuantityString(R.plurals.message_view_attachment_summary, count, count, size)
        val label = if (count == 1) R.string.message_view_attachments_view else R.string.message_view_attachments_view_all
        messageHeaderView.setAttachmentSummary(summary, context.getString(label))
    }

    fun showCryptoProviderNotConfigured(info: MessageViewInfo) =
        showCryptoPanel(info, CryptoPanel.MISSING_PROVIDER, null)

    fun showCryptoPanel(info: MessageViewInfo, panel: CryptoPanel, icon: Drawable?) {
        retirePendingBody()
        resetAndPrepareMessageView(info)
        val layout = when (panel) {
            CryptoPanel.INCOMPLETE -> R.layout.message_content_crypto_incomplete
            CryptoPanel.ERROR -> R.layout.message_content_crypto_error
            CryptoPanel.CANCELLED -> R.layout.message_content_crypto_cancelled
            CryptoPanel.MISSING_PROVIDER -> R.layout.message_content_crypto_no_provider
            else -> error("Not a security result panel")
        }
        val view = layoutInflater.inflate(layout, containerView, false)
        if (panel != CryptoPanel.MISSING_PROVIDER) setCryptoProviderIcon(icon, view)
        when (panel) {
            CryptoPanel.ERROR -> {
                val text = view.findViewById<NativeXmlTextView>(R.id.crypto_error_text)
                info.cryptoResultAnnotation.openPgpError?.let { text.text = it.message }
            }
            CryptoPanel.CANCELLED -> view.findViewById<View>(R.id.crypto_cancelled_retry)
                .setOnClickListener { messageCryptoPresenter?.onClickRetryCryptoOperation() }
            CryptoPanel.MISSING_PROVIDER -> view.findViewById<View>(R.id.crypto_settings)
                .setOnClickListener { messageCryptoPresenter?.onClickConfigureProvider() }
            else -> Unit
        }
        containerView.addView(view)
        showContent()
    }

    private fun setCryptoProviderIcon(openPgpApiProviderIcon: Drawable?, view: View) {
        val cryptoProviderIcon = view.findViewById<ImageView>(R.id.crypto_error_icon)
        if (openPgpApiProviderIcon != null) {
            cryptoProviderIcon.setImageDrawable(openPgpApiProviderIcon)
        } else {
            cryptoProviderIcon.setImageResource(R.drawable.status_lock_error)
            cryptoProviderIcon.setColorFilter(context.theme.resolveColorAttribute(R.attr.openpgp_red))
        }
    }

    fun setHeaders(message: Message?, account: LegacyAccount?, showStar: Boolean) {
        clearHeaderContactNames()
        val lookup = messageHeaderView.populate(message, account, showStar, showAccountIndicator, isSelectedReader())
        if (lookup != null && account != null) {
            headerNames.bind(
                lookup = { if (contactPermissionResolver.hasContactPermission()) lookup.get() else null },
                current = { isAttachedToWindow && isSelectedReader() },
                authorize = {
                    contactPermissionResolver.hasContactPermission() && allowsReaderContactNames(
                        account, accountManager.findById(account.id), isSelectedReader(), messageHeaderView.allowsContactNames(),
                    )
                },
                deliver = { messageHeaderView.bindNames(it) },
            )
        }
        messageHeaderView.visibility = VISIBLE
        resolveHeaderContactNames()
    }

    private fun resolveHeaderContactNames() = headerNames.resolve(
        scope = { findViewTreeLifecycleOwner()?.lifecycleScope },
        enabled = { messageHeaderView.allowsContactNames() },
    )

    internal fun clearHeaderContactNames() = headerNames.clear()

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
        pictures(Pictures.Forecast, hasExternalImages, showPictures == ShowPictures.ALWAYS, renderPlainFormat)
    }

    internal fun retirePendingImageConsent() {
        if (pendingPictureConsent) pictures(Pictures.Retire)
    }

    private fun pictures(event: Pictures, a: Boolean = false, b: Boolean = false, c: Boolean = false): Int {
        val plan = ReaderPresentation.headerImages(pictureState, event.ordinal, a, b, c)
        pictureState = plan and 7
        val effect = plan ushr 4
        if (effect == 2) imageConsent = null
        if (effect == 1 || effect == 2) refreshHeaderActions()
        return effect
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
                isAttachedToWindow && isSelectedReader() && !hasManualChoice &&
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
        feedback(Feedback.Schedule)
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
        feedback(Feedback.Pause)
        bindNumericProgress(terminal = true)
        contactImageGate.pause()
        headerNames.pause()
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
        feedback(Feedback.Stop)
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
        feedback(Feedback.Remainder)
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
        feedback(Feedback.Reset)
        beginLoadingFeedback()
    }

    internal fun beginLoadingFeedback() = feedback(Feedback.Begin, LOADING_INDICATOR_DELAY.toInt())

    // Cheap Android admission before crossing JNI. The absolute expiry was
    // issued by Rust; only the mounted selected page may send a timed update.
    internal fun setSelectedLoadingProgress(current: Int, max: Int) {
        if (!acceptsNumericProgress(max)) return
        val deadline = loadingFeedbackDeadline
        if (deadline == 0L || !isAttachedToWindow || !isSelectedReader() || SystemClock.uptimeMillis() < deadline) return
        feedback(Feedback.Progress, current, max)
    }

    fun setLoadingProgress(progress: Int, max: Int) {
        if (acceptsNumericProgress(max)) feedback(Feedback.Progress, progress, max)
    }

    private fun acceptsNumericProgress(max: Int) = max > 0 && loadFailurePane == null && remainderError == null

    private fun feedback(event: Feedback, current: Int = 0, max: Int = 0) {
        val deadline = loadingFeedbackDeadline
        if (deadline == 0L && (event == Feedback.Stop || event == Feedback.Schedule || event == Feedback.Reveal)) return
        val now = if (event == Feedback.Begin && deadline == 0L) SystemClock.uptimeMillis() else 0L
        val spinner = event == Feedback.Begin || event == Feedback.Schedule || event == Feedback.Reveal
        val canReveal = spinner && isAttachedToWindow && isSelectedReader() && viewAnimator.displayedChild == 0
        val facts = (if (canReveal) 1 else 0) + (if (spinner && loadingIndicator?.visibility == VISIBLE) 2 else 0)
        val plan = ReaderPresentation.feedbackV1(loadingFeedback, event.ordinal, now, facts, current, max)
        if (plan and 8L != 0L) {
            hideLoadingFeedback()
            if (plan and 16L != 0L) {
                earlyPress?.close()
                mountNumericProgress()
                viewAnimator.displayedChild = 1
                loadingFeedback = loadingFeedback or (plan and 32L)
            }
            showPendingCover(false)
            // Mount and its cover callback must observe the previous level.
            val level = 0x3fffL shl 6
            loadingFeedback = (loadingFeedback and level.inv()) or (plan and level)
            bindNumericProgress()
            return
        }
        if (event == Feedback.Reset) {
            // Reset the level before painting; retire numeric admission after the terminal paint.
            loadingFeedback = plan or (loadingFeedback and 32L)
            bindNumericProgress(terminal = true)
            loadingFeedback = loadingFeedback and 32L.inv()
            return
        }
        loadingFeedback = plan and 31L.inv()
        when ((plan and 7L).toInt()) {
            1 -> {
                removeCallbacks(revealLoadingFeedback)
                postDelayed(revealLoadingFeedback, (loadingFeedbackDeadline - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            }
            2 -> {
                val indicator = loadingIndicator ?: (findViewById<ViewStub>(R.id.reader_loading_stub)
                    .inflate() as NativeIndeterminateProgressView).also { loadingIndicator = it }
                indicator.visibility = VISIBLE
                showPendingCover(false)
            }
            4 -> hideLoadingFeedback()
        }
    }

    private fun hideLoadingFeedback() {
        removeCallbacks(revealLoadingFeedback)
        val wasVisible = loadingIndicator?.visibility == VISIBLE
        loadingIndicator?.visibility = GONE
        if (wasVisible && viewAnimator.displayedChild == 0) showPendingCover(true)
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
        val target = ((loadingFeedback ushr 6) and 0x3fffL).toInt()
        if (!terminal && target == indicator.progress) return
        val layer = (indicator.progressDrawable as? LayerDrawable)?.findDrawableByLayerId(android.R.id.progress)
        val previous = layer?.level
        progressMotion?.cancel()
        progressMotion = null
        // Keep the framework accessibility range authoritative while only the painted fill moves.
        indicator.setProgress(target, false)
        if (layer != null && previous != null) {
            if (!terminal && indicator.isShown && ValueAnimator.areAnimatorsEnabled() && previous != target) {
                layer.level = previous
                progressMotion = ObjectAnimator.ofInt(layer, "level", previous, target).apply {
                    duration = 80L
                    start()
                }
            } else layer.level = target
        }
    }

    public override fun onSaveInstanceState(): Parcelable {
        val superState = super.onSaveInstanceState()
        val savedState = SavedState(superState)
        savedState.remoteImageOverride = when (pictureState and 6) { 2 -> true; 4 -> false; else -> null }
        return savedState
    }

    public override fun onRestoreInstanceState(state: Parcelable) {
        val savedState = state as SavedState
        super.onRestoreInstanceState(savedState.superState)
        pictureState = (pictureState and 1) or when (savedState.remoteImageOverride) { true -> 2; false -> 4; null -> 0 }
    }

    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        val messageContainerViewCandidate = containerView.getChildAt(0)
        if (messageContainerViewCandidate is MessageContainerView) {
            messageContainerViewCandidate.refreshAttachmentThumbnail(attachment)
        }
    }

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
