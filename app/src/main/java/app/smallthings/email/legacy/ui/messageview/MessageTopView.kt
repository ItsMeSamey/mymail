package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.drawable.Drawable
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
            if (isAttachedToWindow) bindPendingBackdrop(context.reverbUiEnvironment())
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
    private var numericProgress: NativeDeterminateLinearProgress? = null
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
    private var extraHeaderContainer: View? = null
    private var pendingPictureConsent = false
    private class FooterBody(val view: MessageContainerView, val info: MessageViewInfo, val account: LegacyAccount)
    private var footerBody: FooterBody? = null
    private var footerPaused = true
    private var bindingFooterBody = false
    private var compactRequested = false
    private var compactActions = false
    private val headerFontMetrics = Paint.FontMetricsInt()
    private var measuredFooterWidth = -1
    private var measuredActionStripHeight = 0
    private var pendingRemainderHeight = -1
    private var footer: ReaderActionStrip? = null
    private var footerConsent: ImageConsent? = null
    private val footerAccountDispatcher = Dispatchers.IO
    private val footerCommands = mutableMapOf<Any, Job>()

    private fun cancelFooterCommands() {
        if (footerCommands.isEmpty()) return
        val jobs = footerCommands.values.toList()
        footerCommands.clear()
        jobs.forEach { it.cancel() }
    }

    private fun validateFooterCommand(
        key: Any,
        body: FooterBody,
        ownsAction: () -> Boolean,
        activate: () -> Unit,
    ): Boolean {
        if (!ownsFooterBody(body) || !ownsAction()) return false
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return false
        if (footerCommands[key]?.isActive == true) return true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                var retryDelay = 16L
                while (ownsFooterBody(body) && ownsAction()) {
                    val matches = withContext(footerAccountDispatcher) {
                        try {
                            hasSameReaderAccount(body.account, accountManager.findById(body.account.id))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: RuntimeException) {
                            false
                        }
                    }
                    if (!matches || !ownsFooterBody(body) || !ownsAction()) return@launch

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
                if (footerCommands[key] === coroutineContext[Job]) footerCommands.remove(key)
            }
        }
        footerCommands[key] = job
        return job.start()
    }
    internal var onFooterNavigation: ((MessageViewInfo, Int) -> Unit)? = null

    internal fun setCompactActions(enabled: Boolean) {
        if (compactRequested == enabled) return
        compactRequested = enabled
        setFooterPlacement(enabled)
        if (imageConsent != null || pendingPictureConsent) showShowPicturesButton(pendingPictureConsent)
        requestLayout()
    }

    private fun setFooterPlacement(show: Boolean) {
        if (compactActions == show) return
        cancelFooterCommands()
        compactActions = show
        refreshFooter()
        refreshImageConsentMenu()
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
            measureReader(widthMeasureSpec, heightMeasureSpec, null)
            return
        }
        geometry.measured = true
        if (geometry.laidOut) clearFirstGeometryTrace()
        geometry.geometryPhase("selected-first-measure-start", "selected-first-measure-complete") {
            measureReader(widthMeasureSpec, heightMeasureSpec, geometry)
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

    private fun measureReader(widthMeasureSpec: Int, heightMeasureSpec: Int, geometry: FirstGeometryTrace?) {
        if (!compactRequested || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED ||
            MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val width = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val height = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        if (width != measuredFooterWidth) {
            val mountedFooter = footer
            measuredActionStripHeight = geometry.geometryPhase(
                if (mountedFooter == null) "reader-detached-action-strip-probe-start" else "reader-mounted-action-strip-probe-start",
                if (mountedFooter == null) "reader-detached-action-strip-probe-complete" else "reader-mounted-action-strip-probe-complete",
            ) {
                val probe = mountedFooter ?: ReaderActionStrip(context, null, false, false) {}
                probe.group.measure(exactWidth, natural)
                probe.group.measuredHeight
            }
            measuredFooterWidth = width
            pendingRemainderHeight = -1
        }
        val incomplete = footerBody?.info?.isMessageIncomplete
        if (incomplete == null && pendingRemainderHeight < 0) {
            // Until the MIME result arrives, account for a possible download action.
            pendingRemainderHeight = geometry.geometryPhase(
                "reader-detached-remainder-probe-start", "reader-detached-remainder-probe-complete",
            ) {
                val remainder = LayoutInflater.from(context).inflate(R.layout.reader_download_remainder, this, false)
                val margin = (32 * resources.displayMetrics.density).toInt()
                remainder.measure(MeasureSpec.makeMeasureSpec((width - margin).coerceAtLeast(0), MeasureSpec.EXACTLY), natural)
                remainder.measuredHeight
            }
        }
        // The weighted scroll viewport measures the real header, including an expanded subject.
        geometry.geometryPhase("reader-parent-first-measure-start", "reader-parent-first-measure-complete") {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        val header = findViewById<MessageHeader>(R.id.header_container)
        val subject = header.findViewById<TextView>(R.id.subject)
        val from = header.findViewById<TextView>(R.id.from)
        val date = header.findViewById<TextView>(R.id.date)
        val recipients = header.findViewById<TextView>(R.id.recipient_names)
        fun textHeight(text: TextView, lines: Int): Int {
            text.paint.getFontMetricsInt(headerFontMetrics)
            return headerFontMetrics.bottom - headerFontMetrics.top + (lines - 1) * text.lineHeight +
                text.compoundPaddingTop + text.compoundPaddingBottom
        }
        // Allow the full collapsed subject and stacked metadata before the index or envelope arrives.
        // The measured header also covers an explicitly expanded subject and any current badge.
        val measuredTitle = if (header.visibility == GONE) 0 else (subject.parent as View).measuredHeight
        val titleRow = maxOf(measuredTitle, textHeight(subject, 3))
        val metadata = maxOf(textHeight(from, 1), textHeight(recipients, 1)) + textHeight(date, 2)
        val badgeRoom = if (showAccountIndicator) {
            val badge = header.findViewById<View>(R.id.account_name)
            maxOf(badge?.measuredHeight ?: 0, textHeight(recipients, 1)) +
                (20 * resources.displayMetrics.density).toInt()
        } else 0
        val measuredHeader = if (header.visibility == GONE) 0 else header.measuredHeight
        val headerRoom = maxOf(measuredHeader, titleRow + metadata + badgeRoom)
        val line = bodyCover.lineHeight
        val minBody = maxOf((48 * resources.displayMetrics.density).toInt(), line * 3)
        val remainderHeight = when (incomplete) {
            true -> downloadRemainderButton?.measuredHeight ?: 0
            false -> 0
            null -> pendingRemainderHeight
        }
        val show = height - measuredActionStripHeight - remainderHeight - headerRoom >= minBody
        if (show != compactActions) {
            geometry.geometryPhase("reader-footer-placement-change-start", "reader-footer-placement-change-complete") {
                setFooterPlacement(show)
            }
            geometry.geometryPhase("reader-parent-second-measure-start", "reader-parent-second-measure-complete") {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    private fun ownsFooterBody(body: FooterBody): Boolean = !footerPaused && isAttachedToWindow &&
        isSelectedReader() && !pendingPictureConsent && footerBody === body && hasDisplayedMessageBody() &&
        containerView.getChildAt(0) === body.view

    private fun refreshFooter() {
        if (bindingFooterBody) return
        if (!compactActions) {
            footer?.retire()
            footer = null
            footerConsent = null
            return
        }
        val body = footerBody?.takeIf { !pendingPictureConsent && ownsFooterBody(it) }
        val consent = imageConsent
        val blocked = consent != null || pendingPictureConsent
        val canReply = body != null && ReplyAction.REPLY in
            messageHeaderView.readerReplyActions()
        val old = footer
        if (old != null && old.owner === body?.view && old.blocked == blocked && old.canReply == canReply && footerConsent === consent) return
        val restoreFocus = old?.group?.findFocus()?.id
        if (old != null) cancelFooterCommands()
        old?.retire()
        lateinit var bound: ReaderActionStrip
        bound = ReaderActionStrip(context, body?.view, blocked, canReply) { id ->
            if (body != null) {
                val key = bound.group.findViewById<View>(id)
                validateFooterCommand(key, body, ownsAction = { footer === bound && key.isEnabled }) {
                    when (id) {
                        R.id.reader_footer_images -> if (consent != null && consent.body === body.view) {
                            showValidatedImages(consent)
                        }
                        R.id.reader_footer_forward -> if (!blocked) onFooterNavigation?.invoke(body.info, id)
                        R.id.reader_footer_reply -> if (canReply) onFooterNavigation?.invoke(body.info, id)
                    }
                }
            }
        }
        footer = bound
        footerConsent = consent
        addView(bound.group, indexOfChild(findViewById<View>(R.id.message_scrollview)) + 1,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (restoreFocus != null && body != null) {
            val target = if (restoreFocus == R.id.reader_footer_reply) bound.reply
                else if (blocked) bound.images else bound.forward
            if (target.isEnabled) target.requestFocus()
        }
    }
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

        messageHeaderView = findViewById(R.id.header_container)
        headerFooter = findViewById<ReaderHeaderFooter>(R.id.reader_header_footer).apply {
            onOverflowPlacementChanged = {
                // An inert pending footer has no action to publish to the activity menu.
                if (imageConsent != null) refreshImageConsentMenu()
            }
        }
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
        measuredFooterWidth = -1
        footer?.retire()
        footer = null
        refreshFooter()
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
        bindPendingBackdrop(ui)
        if (!::progressSlot.isInitialized) return
        progressEnvironment = ui
        numericProgress?.let { NativeForeground.bindProgress(it, ui.colors.pageControls) }
        bindNumericProgress()
        progressText?.bindNativeTextRole(NativeTextRole.CONTENT)
    }

    private fun bindPendingBackdrop(ui: ReverbUiEnvironment) {
        val retained = pendingBackdrop
        if (retained != null) {
            ui.appearance.backdrops.bindPage(retained, ui.colors)
        } else {
            pendingCover?.let { pendingBackdrop = ui.appearance.backdrops.attachPage(it, ui.colors) }
        }
    }

    fun setShowAccountIndicator(showAccountIndicator: Boolean) {
        this.showAccountIndicator = showAccountIndicator
    }

    private fun refreshImageConsentMenu() {
        removeCallbacks(publishImageConsentMenu)
        post(publishImageConsentMenu)
    }

    internal fun imageConsentMenuOwner(): MessageContainerView? = imageConsent?.takeIf { consent ->
        if (compactRequested) {
            !compactActions && footerBody?.takeIf { it.view === consent.body }?.let(::ownsFooterBody) == true &&
                ownsImageConsent(consent)
        } else {
            headerFooter.isConsentInOverflow && hasDisplayedMessageBody() && canConsentToImages(consent)
        }
    }?.body

    internal fun consentToImagesFromMenu(
        owner: MessageContainerView,
        menuOwner: Any = owner,
        ownsMenu: () -> Boolean = { true },
    ): Boolean {
        if (imageConsentMenuOwner() !== owner) return false
        val consent = imageConsent ?: return false
        if (!compactRequested) return consentToImages(consent)
        val body = footerBody ?: return false
        return validateFooterCommand(menuOwner, body, ownsAction = {
            ownsMenu() && compactRequested && !compactActions && imageConsent === consent && ownsImageConsent(consent)
        }) { showValidatedImages(consent) }
    }

    private fun ownsImageConsent(consent: ImageConsent): Boolean = imageConsent === consent &&
        !pendingPictureConsent && !showPicturesButtonClicked && isSelectedReader() &&
        containerView.getChildAt(0) === consent.body

    private fun canConsentToImages(consent: ImageConsent): Boolean = ownsImageConsent(consent) &&
        hasSameReaderAccount(consent.account, accountManager.findById(consent.account.id))

    private fun consentToImages(consent: ImageConsent): Boolean {
        if (!canConsentToImages(consent)) return false
        return showValidatedImages(consent)
    }

    private fun showValidatedImages(consent: ImageConsent): Boolean {
        if (!ownsImageConsent(consent)) return false
        showPicturesButtonClicked = true
        contactImageGate.clear()
        consent.body.showPictures()
        hideShowPicturesButton()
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
        footerBody = null
        cancelFooterCommands()
        refreshFooter()
        stopLoadingFeedback()
        bindNumericProgress(terminal = true)
        clearLoadFailure()
        contactImageGate.clear()
        clearImageConsentMenuOwner()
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
        selectedRenderer: ((ReaderBodyPool, Context) -> NativeMessageBodyView?)?,
    ) {
        // Reject the old owner before any renderer or hierarchy callback. Publish the new
        // physical buttons once this synchronous bind has either succeeded or unwound.
        val alreadyBinding = bindingFooterBody
        bindingFooterBody = true
        cancelFooterCommands()
        footerBody = null
        try {
            bindMessageBody(account, messageViewInfo, earlyOwner, selectedRenderer)
        } finally {
            bindingFooterBody = alreadyBinding
            refreshFooter()
        }
    }

    private fun bindMessageBody(
        account: LegacyAccount,
        messageViewInfo: MessageViewInfo,
        earlyOwner: PressedReaderDocument?,
        selectedRenderer: ((ReaderBodyPool, Context) -> NativeMessageBodyView?)?,
    ) {
        val wasPendingConsent = pendingPictureConsent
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
            takeSelectedTheme?.invoke(messageViewInfo)?.let(view::seedSelectedTheme)
        }
        val startWhenShown = view.displayMessageViewContainer(
            messageViewInfo,
            renderPlainFormat,
            allowRemotePictures = {
                showPicturesButtonClicked || account.showPictures == ShowPictures.ALWAYS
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
            if (view.hasHiddenExternalImages && !showPicturesButtonClicked) {
                val contactBased = account.showPictures == ShowPictures.ONLY_FROM_CONTACTS
                imageConsent = ImageConsent(view, account)
                showShowPicturesButton()
                refreshImageConsentMenu()
                if (contactBased) {
                    deferContactPictures(account, messageViewInfo.message, view, wasPendingConsent)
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
        footerBody = FooterBody(view, messageViewInfo, account)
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

    fun setOnToggleFlagClickListener(listener: OnClickListener?) {
        messageHeaderView.setOnFlagListener(listener)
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
        pendingPictureConsent = pending
        if (compactRequested) {
            if (extraHeaderContainer != null) headerFooter.placeConsent(GONE)
            refreshFooter()
            return
        }
        val header = extraHeaderContainer ?: findViewById<ViewStub>(R.id.reader_show_pictures_stub)
            .inflate().also {
                it.findViewById<View>(R.id.show_pictures).setOnClickListener {
                    if (headerFooter.isConsentInOverflow) return@setOnClickListener
                    imageConsent?.let(::consentToImages)
                }
                extraHeaderContainer = it
            }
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
        refreshFooter()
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
                val keepInlineSlot = wasPendingConsent && headerFooter.isConsentInline
                container.showPictures()
                hideShowPicturesButton(keepInlineSlot)
            },
        )
        resolveContactPictures()
    }

    internal fun resumeReaderPresentation() {
        footerPaused = false
        refreshFooter()
        if (compactRequested && !compactActions && imageConsent != null) refreshImageConsentMenu()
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
        footerPaused = true
        cancelFooterCommands()
        refreshFooter()
        if (compactRequested && !compactActions && imageConsent != null) refreshImageConsentMenu()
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
        refreshFooter()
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
