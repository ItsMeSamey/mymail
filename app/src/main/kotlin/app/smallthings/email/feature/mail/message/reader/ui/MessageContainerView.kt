package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.backend.MailNativeLibrary
import android.content.ClipData
import android.content.ClipboardManager
import android.annotation.SuppressLint
import android.app.DownloadManager
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.core.android.webkit.WebViewConfig
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewStub
import android.view.ViewGroup
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.app.ShareCompat.IntentBuilder
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.smallthings.email.legacy.helper.MailTo
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.ReaderImageDocument
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.android.contact.ContactIntentHelper
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.AttachmentCard
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.smallthingz.ui.NativeWindowBackdrop

// Wire order matches reader_session::presentation. No View, callback or
// message data leaves the Android lifecycle owner.
private enum class DocumentEvent {
    Start, StartReadable, Unsupported, Budget, Recover, Mount, Defer, Commit,
    Fail, Report, Pause, Resume, Detach, Close,
}

private enum class DocumentPhase { Idle, Compact, Extended, Bounded, Readable, Failed, Reported, Closed }

internal object ReaderPresentation {
    init { MailNativeLibrary.load() }
    external fun preview(event: Int, owned: Boolean, ticket: Boolean, geometry: Boolean): Int
    external fun wake(attempts: Int, sized: Boolean, shown: Boolean): Int
    external fun advance(scene: Long, event: Int, ticket: Long): Long
    external fun feedbackV1(state: Long, event: Int, time: Long, facts: Int, current: Int, maximum: Int): Long
    external fun document(state: Int, event: Int, closed: Boolean, readable: Boolean): Int
    external fun headerImages(state: Int, event: Int, a: Boolean, b: Boolean, c: Boolean): Int
    external fun contact(state: Int, event: Int, current: Boolean, value: Boolean): Int
    external fun surface(
        scene: Long, ticket: Long, visible: Boolean, empty: Boolean, cards: Boolean,
        pending: Boolean, cardsVisible: Boolean, noBody: Boolean, window: Boolean,
        evidence: Int, html: Boolean, hiddenImages: Boolean, granted: Boolean,
    ): Int
}

private val unsignedDividerStripes = intArrayOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)

@SuppressLint("RestrictedApi") // AppCompat supplies only the menu model. NativeMailMenu owns the window.
class MessageContainerView(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs),
    KoinComponent {

    private val displayHtml: DisplayHtml by inject()
    private val webViewConfigProvider: WebViewConfigProvider by inject()
    private val clipboardManager: ClipboardManager by inject()

    private lateinit var layoutInflater: LayoutInflater

    internal var originalColors = false
    internal var readableOnly = false
    private var colorMinimumHeight: Int? = null

    internal fun canChangeColors() = !released && !readableOnly && usesHtmlPresentation &&
        nativeDocumentGeneration == documentGeneration && isAttachedToWindow && selectedForPresentation()

    internal fun changeColors(original: Boolean): Boolean {
        if (!canChangeColors() || original == originalColors) return false
        val body = nativeBody ?: return false
        originalColors = original
        // Keep the same scrolling extent until the replacement content is mounted.
        colorMinimumHeight = colorMinimumHeight ?: body.minimumHeight
        body.minimumHeight = maxOf(body.minimumHeight, body.height)
        refreshDisplayedContent()
        return true
    }

    private fun releaseColorHeight() {
        colorMinimumHeight?.let { nativeBody?.minimumHeight = it }
        colorMinimumHeight = null
    }
    private var bodyPool: ReaderBodyPool? = null
    internal var onDocumentReadyForDraw: (() -> Unit)? = null
    internal var onDocumentLoadFailed: (() -> Unit)? = null
    internal var onBodyDrawn: (() -> Unit)? = null
    internal var readerQaTrace: ReaderOpenQaTrace.Trace? = null
    private var pendingAttachmentRender: (() -> Unit)? = null
    private var nativeBody: NativeMessageBodyView? = null
    private lateinit var attachmentsContainer: ViewGroup
    private var unsignedTextDivider: View? = null

    // A fixed-width Rust lease replaces independent active/paused/ready/error
    // flags. Ticket equality also covers fallback and repeated mount attempts.
    private var scene = 0L
    private val phase get() = DocumentPhase.entries[(scene and 7L).toInt()]
    private val fallbackRequested get() = (scene and 7L) in 2L..4L
    private val released get() = phase == DocumentPhase.Closed
    private val extendedPaused get() = (scene and 32L) != 0L
    internal val documentGeneration get() = scene ushr 8
    internal val nativeDocumentGeneration: Long? get() = if ((scene and 16L) != 0L) documentGeneration else null
    private var binding: DocumentBinding? = null

    private fun step(event: DocumentEvent, ticket: Long = documentGeneration): Boolean {
        val next = ReaderPresentation.advance(scene, event.ordinal, ticket)
        if (next == scene) return false
        scene = next
        return true
    }

    private val presentDocumentFailure = Runnable {
        val ticket = documentGeneration
        if (isAttachedToWindow && selectedForPresentation() && step(DocumentEvent.Report, ticket)) {
            onDocumentLoadFailed?.invoke()
        }
    }
    internal var onImageConsentChanged: (() -> Unit)? = null
    private var currentHtmlText: String? = null
    private var displayedMessage: MessageViewInfo? = null
    private var attachmentReaderViewModel: MessageReaderViewContract.ViewModel<Part>? = null
    private var attachmentOwnerLifecycle: Lifecycle? = null
    private val readerAttachments = mutableListOf<AttachmentViewInfo>()
    private var readerAttachmentsByKey = emptyMap<AttachmentMatchKey, AttachmentViewInfo>()
    private var attachmentCallback: AttachmentViewCallback? = null
    private var currentAttachmentResolver: AttachmentResolver? = null
    private var contextActions: NativeMailMenu? = null

    public override fun onFinishInflate() {
        super.onFinishInflate()

        layoutInflater = LayoutInflater.from(context)

        attachmentsContainer = findViewById(R.id.attachments_container)
    }

    private val frameAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = resumeFrame()
        override fun onViewDetachedFromWindow(view: View) {
            suspendProvider(DocumentEvent.Detach)
            pauseFrame()
        }
    }

    internal fun seedSelectedTheme(projection: app.smallthings.email.legacy.view.NativeReaderProjection) {
        nativeBody?.seedPressedProjection(projection)
    }

    internal fun mountRenderer(selectedRenderer: ((ReaderBodyPool, Context) -> NativeMessageBodyView?)? = null) {
        if (nativeBody != null) return
        val pool = ReaderBodyPool.from(context)
        bodyPool = pool
        val body = pool?.let { selectedRenderer?.invoke(it, context) ?: it.acquire(context) }
            ?: NativeMessageBodyView(context)
        body.id = R.id.message_content
        body.isSaveEnabled = false
        body.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        body.visibility = VISIBLE
        body.setLinkListener { url ->
            if (ownsNativeDocument(body)) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                startActivityIfAvailable(context, intent)
            }
        }
        body.setContentTargetListener { target -> showNativeContextActions(body, target.link, target.linkText, target.imageSource) }
        body.extendedTarget = { link, text, image -> showNativeContextActions(body, link, text, image) }
        nativeBody = body
        body.addOnAttachStateChangeListener(frameAttachment)
        if (body.parent !== this) {
            addView(body, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun ownsNativeDocument(body: NativeMessageBodyView): Boolean =
        !released && nativeBody === body && nativeDocumentGeneration == documentGeneration &&
            body.isAttachedToWindow && body.isShown && body.hasWindowFocus() &&
            selectedForPresentation() &&
            findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun showNativeContextActions(body: NativeMessageBodyView, link: String?, text: String?, image: String?): Boolean {
        if (!ownsNativeDocument(body)) return false
        val menu = contentActionsFor(link, text, image) ?: return false
        contextActions?.close()
        contextActions = NativeMailMenu(body, menu).also { it.show() }
        return true
    }

    internal fun contentActionsFor(link: String?, linkText: String?, image: String?): MenuBuilder? {
        val uri = link?.let(Uri::parse)
        val imageUri = image?.let(Uri::parse)
        val cid = imageUri?.takeIf { it.scheme.equals("cid", ignoreCase = true) }
        val inline = cid?.let(::resolveCidImage)
        val plan = NativeMessageCapability.contentMenu(uri?.let { it.scheme.orEmpty() }, !linkText.isNullOrEmpty(),
            if (cid != null) "cid" else imageUri?.let { it.scheme.orEmpty() }, inline != null)
        val heading = when (plan ushr 28) {
            1 -> link
            2 -> uri?.schemeSpecificPart
            3 -> uri?.let { MailTo.primaryRecipient(it) }
            4 -> context.getString(R.string.webview_contextmenu_image_title)
            5 -> image
            else -> null
        } ?: return null
        val menu = MenuBuilder(context)
        menu.add(Menu.NONE, Int.MAX_VALUE, 0, heading).isEnabled = false
        val generation = documentGeneration
        fun view(target: Uri) = startActivityIfAvailable(context, Intent(Intent.ACTION_VIEW, target))
        fun copy(label: Int, value: String) = clipboardManager.setPrimaryClip(ClipData.newPlainText(context.getString(label), value))
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (action(plan, item.itemId)) {
                Action.OPEN -> view(checkNotNull(uri))
                Action.SHARE -> IntentBuilder(context).setType("text/plain").setText(heading).startChooser()
                Action.COPY_LINK -> copy(R.string.webview_contextmenu_link_clipboard_label, heading)
                Action.COPY_TEXT -> copy(R.string.webview_contextmenu_link_clipboard_label, checkNotNull(linkText))
                Action.VIEW_IMAGE -> view(checkNotNull(imageUri))
                Action.DOWNLOAD -> downloadImage(checkNotNull(imageUri))
                Action.COPY_IMAGE -> copy(R.string.webview_contextmenu_image_clipboard_label, checkNotNull(image))
                Action.VIEW_PART, Action.SAVE_PART -> {
                    val callback = attachmentCallback ?: return@OnMenuItemClickListener false
                    if (inline == null || cid == null || resolveCidImage(cid) !== inline) return@OnMenuItemClickListener false
                    if (action(plan, item.itemId) == Action.VIEW_PART) callback.onViewAttachment(inline)
                    else callback.onSaveAttachment(inline)
                }
                Action.DIAL -> view(Uri.parse("tel:" + heading))
                Action.ADD_PHONE -> startActivityIfAvailable(context, ContactIntentHelper.getAddPhoneContactIntent(heading))
                Action.COPY_PHONE -> copy(R.string.webview_contextmenu_phone_clipboard_label, heading)
                Action.SEND -> view(Uri.fromParts("mailto", heading, null))
                Action.ADD_EMAIL -> startActivityIfAvailable(context, ContactIntentHelper.getAddEmailContactIntent(Address(heading)))
                Action.COPY_EMAIL -> copy(R.string.webview_contextmenu_email_clipboard_label, heading)
                Action.NONE -> return@OnMenuItemClickListener false
            }
            true
        }
        for (id in 1..7) {
            val item = action(plan, id)
            if (item != Action.NONE) menu.add(Menu.NONE, id, id, item.label).setIcon(item.icon).setOnMenuItemClickListener(listener)
        }
        return menu
    }

    private fun downloadImage(uri: Uri) {
        val request = DownloadManager.Request(uri).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val filename = uri.lastPathSegment
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }

            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        }

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        downloadManager.enqueue(request)
    }

    private fun resolveCidImage(uri: Uri): AttachmentViewInfo? {
        val cid = uri.schemeSpecificPart ?: return null
        val internalUri = currentAttachmentResolver?.getAttachmentUriForContentId(cid) ?: return null
        return readerAttachments.lastOrNull { it.internalUri == internalUri && it.hasReaderActions }
    }

    private fun startActivityIfAvailable(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.error_activity_not_found, Toast.LENGTH_LONG).show()
        }
    }

    internal fun allowsRemoteImagesForPrint(message: MessageViewInfo): Boolean {
        if (released || displayedMessage !== message) return false
        return nativeDocumentGeneration == documentGeneration && allowSelectedRemoteImages
    }

    // One document owns the grant, not the retained renderer or its previous layout.
    private enum class Pictures { Html, Plain, Discover, Allow, Block, Hide, Show, Hidden, Visible, Readable }
    private var pictures = 0
    private val usesHtmlPresentation get() = (pictures and 1) != 0
    internal val containsRemoteImages get() = (pictures and 2) != 0
    @get:JvmName("hasHiddenExternalImages")
    val hasHiddenExternalImages get() = (pictures and 4) != 0
    private val allowSelectedRemoteImages get() = (pictures and 8) != 0
    internal val showingRemoteImages get() = allowSelectedRemoteImages

    fun hidePictures() = applyPictures(Pictures.Hide)

    fun showPictures() {
        if (released || readableOnly) return
        nativeBody?.forgetSelectedProjection()
        applyPictures(Pictures.Show)
    }

    private fun applyPictures(event: Pictures) {
        val next = ReaderPresentation.document(pictures, event.ordinal, released, readableOnly)
        pictures = next and 15
        when (next ushr 4) {
            1 -> onImageConsentChanged?.invoke()
            2 -> { refreshDisplayedContent(); applyPictures(Pictures.Hidden) }
            3 -> { nativeBody?.showPictures(); applyPictures(Pictures.Visible) }
        }
    }

    internal fun displayMessageViewContainer(
        messageViewInfo: MessageViewInfo,
        renderPlainFormat: Boolean,
        allowRemotePictures: () -> Boolean,
        hideUnsignedTextDivider: Boolean,
        attachmentCallback: AttachmentViewCallback?,
        messageReaderViewModel: MessageReaderViewContract.ViewModel<Part>,
        canStartAfterShowing: (() -> Boolean)? = null,
    ): (() -> Unit)? {
        // Only this container may use its renderer until release completes.
        check(!released && currentHtmlText == null)
        displayedMessage = messageViewInfo
        applyPictures(if (renderPlainFormat) Pictures.Plain else Pictures.Html)
        this.attachmentCallback = attachmentCallback

        val messageText = if (!renderPlainFormat) {
            messageViewInfo.text
        } else {
            messageViewInfo.textPlainFormatted?.let(displayHtml::wrapPlainTextForReader)
        }

        readerAttachments += messageViewInfo.attachments.orEmpty()
        readerAttachments += messageViewInfo.extraAttachments.orEmpty()

        if (!renderPlainFormat && messageViewInfo.hasExternalImages) {
            applyPictures(Pictures.Discover)
            applyPictures(if (allowRemotePictures()) Pictures.Allow else Pictures.Block)
        }

        val textToDisplay = messageText
            ?: displayHtml.wrapStatusMessage(context.getString(R.string.webview_empty_message))

        currentHtmlText = textToDisplay
        currentAttachmentResolver = messageViewInfo.attachmentResolver
        pendingAttachmentRender = { renderAttachments(messageReaderViewModel, messageViewInfo) }
        val extraText = messageViewInfo.extraText
        if (!extraText.isNullOrEmpty()) {
            // Publish unsigned content in the same bind, before dispatching the body to WebView.
            val section = findViewById<ViewStub>(R.id.reader_unsigned_content_stub).inflate()
            unsignedTextDivider = section.findViewById<View>(R.id.message_unsigned_divider).also {
                it.isGone = hideUnsignedTextDivider
            }
            section.findViewById<NativeXmlTextView>(R.id.message_unsigned_text).text = extraText
            bindUnsignedDividerPalette()
        }
        // A premeasured returned body can otherwise submit while its animator still shows the loader.
        if (canStartAfterShowing != null && !released && !extendedPaused && isAttachedToWindow &&
            (nativeBody?.width ?: 0) > 0 && textToDisplay.length in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX &&
            canStartAfterShowing()
        ) {
            val owner = selectedProjectionOwner(messageViewInfo, textToDisplay, webViewConfigProvider.current())
            if (owner != null && ReaderHtmlCache.shared.hasCommittedWire(owner, textToDisplay)) {
                val expected = documentGeneration
                return {
                    if (!released && displayedMessage === messageViewInfo && documentGeneration == expected) refreshDisplayedContent()
                }
            }
        }
        refreshDisplayedContent()
        return null
    }

    private fun bindUnsignedDividerPalette() {
        val divider = unsignedTextDivider ?: return
        if (!divider.isVisible) return
        val dark = context.nativeThemeIsDark()
        val fill = context.nativeSemanticPalette(dark).error
        for (id in unsignedDividerStripes) {
            val stripe = divider.findViewById<View>(id)
            val retained = stripe.background as? NativeWindowBackdrop
            if (retained == null) {
                stripe.background = NativeWindowBackdrop.foreground(fill, dark)
            } else {
                retained.bind(fill, dark)
            }
        }
    }

    private enum class FrameSurface { BODY, ATTACHMENTS, EMPTY_WINDOW, SEED }
    internal var selectedWindowVisible: () -> Boolean = { false }
    internal var onEmptyWindowFrame: (() -> Unit)? = null
    internal var selectedForPresentation: () -> Boolean = { true }
    internal var exposedForPresentation: () -> Boolean = { true }
    internal var onDocumentInvalidated: (() -> Unit)? = null
    private var armFrame: (() -> Unit)? = null
    private var disarmFrame: (() -> Unit)? = null

    internal fun pauseFrame() {
        nativeBody?.discardPendingWire()
        disarmFrame?.invoke()
        disarmFrame = null
    }

    private fun suspendProvider(event: DocumentEvent) {
        val mounted = (scene and 8L) != 0L
        if (step(event) && mounted) {
            armFrame = null
            nativeBody?.cancelExtended()
        }
    }

    internal fun pauseExtendedDocument() = suspendProvider(DocumentEvent.Pause)

    internal fun resumeExtendedDocument() {
        step(DocumentEvent.Resume)
    }

    private fun mayMountExtended() = !released && !extendedPaused && isAttachedToWindow && selectedForPresentation()
    private fun mountExtendedIfSelected() {
        if (fallbackRequested && (scene and 8L) == 0L && mayMountExtended()) binding?.mount()
    }

    internal fun resumeFrame() {
        mountExtendedIfSelected()
        if (phase == DocumentPhase.Failed) {
            removeCallbacks(presentDocumentFailure)
            post(presentDocumentFailure)
            return
        }
        rememberCurrentProjection()
        if (disarmFrame == null && selectedForPresentation()) armFrame?.invoke()
    }

    private fun rememberCurrentProjection() {
        if (!released && !extendedPaused && !readableOnly && !allowSelectedRemoteImages && usesHtmlPresentation &&
            nativeDocumentGeneration == documentGeneration && isAttachedToWindow && selectedForPresentation()
        ) nativeBody?.rememberSelectedProjection()
    }

    private fun selectedProjectionOwner(info: MessageViewInfo, html: String, config: WebViewConfig): ReaderHtmlCache.ProjectionOwner? {
        if (!usesHtmlPresentation || readableOnly || allowSelectedRemoteImages || info.text !== html ||
            html.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX ||
            info.isMessageIncomplete || info.isSubjectEncrypted || info.cryptoResultAnnotation != null ||
            !info.attachments.isNullOrEmpty() || !info.extraAttachments.isNullOrEmpty() || !info.extraText.isNullOrEmpty()
        ) return null
        val message = info.message as? LocalMessage ?: return null
        if (message.databaseId <= 0 || message.messagePartId <= 0 ||
            (!message.isMimeType("text/html") && !info.hasReaderAlternativeProjection()) ||
            !message.isSet(Flag.X_DOWNLOADED_FULL) || message.isSet(Flag.DELETED) || message.isSet(Flag.DRAFT)
        ) return null
        val ref = message.makeMessageReference()
        return ReaderHtmlCache.ProjectionOwner(message.readerProjectionEpoch, ref.accountId.toString(), ref.folderId,
            message.databaseId, ref.uid, message.messagePartId, config.textZoom, config.autoFitWidth)
    }

    private fun refreshDisplayedContent() {
        if (!step(if (readableOnly) DocumentEvent.StartReadable else DocumentEvent.Start)) return
        val ticket = documentGeneration
        binding = null
        pauseFrame()
        armFrame = null
        removeCallbacks(presentDocumentFailure)
        contextActions?.close()
        contextActions = null
        onDocumentInvalidated?.invoke()
        if (ticket != documentGeneration) return
        val current = DocumentBinding(checkNotNull(nativeBody), checkNotNull(displayedMessage),
            checkNotNull(currentHtmlText), webViewConfigProvider.current())
        binding = current
        current.open(ticket)
    }

    private inner class DocumentBinding(
        private val body: NativeMessageBodyView,
        private val info: MessageViewInfo,
        private val html: String,
        private val config: WebViewConfig,
    ) {
        fun open(ticket: Long) {
            body.retireForSelected()
            if (originalColors) body.configure(config, true) else body.configure(config)
            body.picturesBlocked = {
                if (binding === this && !allowSelectedRemoteImages && !hasHiddenExternalImages) applyPictures(Pictures.Hidden)
            }
            body.selectedProjectionOwner = selectedProjectionOwner(info, html, config)
            if (phase == DocumentPhase.Readable) return fallback(ticket, false)
            body.nativeTableSelected = { mayMountExtended() }
            body.onWindowedNativeTableLost = { finish(ticket, it) }
            body.nextSelectedProjectionTrace = readerQaTrace
            body.display(html, currentAttachmentResolver, { ReaderImageDocument.cacheKey(info) },
                allowSelectedRemoteImages) { finish(ticket, it) }
        }

        private fun finish(ticket: Long, error: Throwable?, lost: Boolean = false) {
            val event = when {
                lost || error is java.io.IOException || error is android.util.AndroidRuntimeException -> DocumentEvent.Recover
                error == null -> DocumentEvent.Commit
                error is org.smallthingz.blitz.UnsupportedDocumentException ->
                    if (error.isInteractiveTableBudget) DocumentEvent.Budget else DocumentEvent.Unsupported
                else -> DocumentEvent.Fail
            }
            val wasReady = nativeDocumentGeneration != null
            if (!step(event, ticket)) return
            if (fallbackRequested && nativeDocumentGeneration == null) return fallback(documentGeneration, wasReady)
            releaseColorHeight()
            if (phase == DocumentPhase.Failed) {
                resumeFrame()
                return
            }
            rememberCurrentProjection()
            onDocumentReadyForDraw?.invoke()
            if (nativeDocumentGeneration == ticket) armSelectedFrame(body, ticket, readerQaTrace)
        }

        private fun fallback(ticket: Long, wasReady: Boolean) {
            body.onWindowedNativeTableLost = null
            body.nativeTableSelected = null
            if (phase == DocumentPhase.Readable) {
                body.forgetSelectedProjection()
                readableOnly = true
            }
            if (wasReady) {
                pauseFrame()
                armFrame = null
                onDocumentInvalidated?.invoke()
                if (ticket != documentGeneration) return
            }
            if (readableOnly) body.cancelExtended()
            body.clearMessage()
            if (readableOnly) applyPictures(Pictures.Readable)
            if (ticket == documentGeneration) mountExtendedIfSelected()
        }

        fun mount() {
            if (binding !== this || !step(DocumentEvent.Mount)) return
            val ticket = documentGeneration
            fun selected() = ticket == documentGeneration && mayMountExtended()
            fun defer() { if (step(DocumentEvent.Defer, ticket)) body.cancelExtended() }
            if (phase == DocumentPhase.Readable) {
                val readable = info.textPlainFormatted?.takeIf { info.hasOriginalPlainText && it.isNotBlank() }
                    ?: info.text ?: html
                body.displayReadable(readable, config, ::selected, ::defer) { finish(ticket, null) }
            } else {
                body.displayExtended(
                    html, config, currentAttachmentResolver, { ReaderImageDocument.cacheKey(info) },
                    allowSelectedRemoteImages, ::selected, ::defer, { finish(ticket, null, lost = true) },
                    boundedTable = phase == DocumentPhase.Bounded,
                ) { finish(ticket, it) }
            }
        }
    }

    private fun armSelectedFrame(
        renderer: View,
        lease: Long,
        trace: ReaderOpenQaTrace.Trace?,
    ) {
        armFrame = {
            val observer = renderer.viewTreeObserver
            val window = renderer.windowToken
            if (renderer.isAttachedToWindow && observer.isAlive && window != null) {
                val bounds = android.graphics.Rect()
                var active = true
                var armed: Runnable? = null
                val hardware = Build.VERSION.SDK_INT >= 29 && renderer.isHardwareAccelerated
                val main = Handler(Looper.getMainLooper())
                val hasCards = readerAttachments.any { !it.inlineAttachment }
                fun ownsDocument() = nativeDocumentGeneration == lease
                fun ownsSurface() = ownsDocument() && selectedForPresentation() && exposedForPresentation() &&
                    renderer.windowToken === window && renderer.viewTreeObserver === observer &&
                    renderer.windowVisibility == VISIBLE && renderer.isShown && renderer.hasWindowFocus()
                var emptyWindowReported = false
                fun surface(): FrameSurface? {
                    if (!active || !ownsSurface()) return null
                    val visible = renderer.getGlobalVisibleRect(bounds)
                    val empty = !visible && renderer.isLaidOut && !renderer.isLayoutRequested &&
                        renderer.width > 0 && renderer.height == 0
                    val pending = pendingAttachmentRender != null
                    val cardsVisible = empty && hasCards && !pending && attachmentsContainer.childCount > 0 &&
                        attachmentsContainer.isShown && attachmentsContainer.getGlobalVisibleRect(bounds)
                    val info = if (cardsVisible) displayedMessage else null
                    val noBody = info?.hasNoViewableBodyParts == true
                    val windowVisible = empty && !emptyWindowReported && (!hasCards || cardsVisible && !noBody) &&
                        selectedWindowVisible()
                    val result = ReaderPresentation.surface(
                        scene, lease, visible, empty, hasCards, pending, cardsVisible, noBody, windowVisible,
                        info?.emptyBodyEvidence?.ordinal ?: 0, usesHtmlPresentation, hasHiddenExternalImages, allowSelectedRemoteImages,
                    )
                    return FrameSurface.entries.getOrNull(result - 1)
                }
                fun mountCards() {
                    val render = pendingAttachmentRender
                    pendingAttachmentRender = null
                    render?.invoke()
                }
                var seedPosted = false
                fun inspect(): FrameSurface? {
                    val current = surface()
                    if (current != FrameSurface.SEED) return current
                    if (!seedPosted) {
                        seedPosted = true
                        main.post {
                            seedPosted = false
                            if (surface() == FrameSurface.SEED) {
                                mountCards()
                                renderer.invalidate()
                            }
                        }
                    }
                    return null
                }
                fun complete(ticket: Runnable, expected: FrameSurface) {
                    if (!active || armed !== ticket) return
                    armed = null
                    if (surface() != expected) {
                        renderer.invalidate()
                        return
                    }
                    if (expected == FrameSurface.EMPTY_WINDOW) {
                        emptyWindowReported = true
                        if (!hasCards) mountCards()
                        if (!ownsDocument()) return
                        trace?.mark(if (hardware) "selected-empty-window-commit" else "selected-empty-window-draw-traversal")
                        onEmptyWindowFrame?.invoke()
                        return
                    }
                    pauseFrame()
                    armFrame = null
                    if (expected == FrameSurface.ATTACHMENTS) {
                        trace?.mark(if (hardware) "selected-attachment-frame-commit" else "selected-attachment-draw-traversal")
                    } else {
                        trace?.markFrame(if (hardware) "selected-frame-commit-validated" else "selected-draw-traversal-validated", renderer) {
                            ownsSurface() && renderer.getGlobalVisibleRect(bounds)
                        }
                    }
                    trace?.mark("selected-body-followup-start")
                    mountCards()
                    if (ownsDocument() && selectedForPresentation()) onBodyDrawn?.invoke()
                    trace?.mark("selected-body-followup-complete")
                }
                var armedSurface: FrameSurface? = null
                val beforeDraw = android.view.ViewTreeObserver.OnPreDrawListener {
                    if (Build.VERSION.SDK_INT >= 29 && hardware) {
                        val current = inspect()
                        if (current != armedSurface || current == null) {
                            armed?.let(observer::unregisterFrameCommitCallback)
                            armed = null
                        }
                        if (current != null && armed == null) {
                            armedSurface = current
                            lateinit var commit: Runnable
                            commit = Runnable { main.post { complete(commit, current) } }
                            armed = commit
                            observer.registerFrameCommitCallback(commit)
                        }
                    }
                    true
                }
                val draw = android.view.ViewTreeObserver.OnDrawListener {
                    val current = inspect()
                    if (!hardware && armed == null && current != null) {
                        lateinit var afterDraw: Runnable
                        afterDraw = Runnable { complete(afterDraw, current) }
                        armed = afterDraw
                        main.post(afterDraw)
                    }
                }
                if (hardware) observer.addOnPreDrawListener(beforeDraw) else observer.addOnDrawListener(draw)
                disarmFrame = {
                    active = false
                    if (observer.isAlive) {
                        if (hardware) observer.removeOnPreDrawListener(beforeDraw) else observer.removeOnDrawListener(draw)
                        if (Build.VERSION.SDK_INT >= 29 && hardware) armed?.let(observer::unregisterFrameCommitCallback)
                    }
                    armed?.let(main::removeCallbacks)
                }
                renderer.invalidate()
            }
        }
        resumeFrame()
    }

    private fun renderAttachments(
        viewModel: MessageReaderViewContract.ViewModel<Part>,
        messageViewInfo: MessageViewInfo,
    ) {
        attachmentReaderViewModel = viewModel
        viewModel.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = messageViewInfo.attachments.orEmpty(),
                extraNonInlineAttachments = messageViewInfo.extraAttachments.orEmpty(),
            ),
        )
        if (readerAttachments.none { !it.inlineAttachment }) return
        readerAttachmentsByKey = buildMap(readerAttachments.size) {
            for (info in readerAttachments) {
                // Keep the first original when the same URI and Part occur more than once.
                putIfAbsent(AttachmentMatchKey(info.uri, info.part), info)
            }
        }
        attachmentsContainer.addView(object : LinearLayout(context) {
            private var collection: Job? = null
            private var renderedBindings = emptyList<Pair<AttachmentUiItem<Part>, AttachmentViewInfo>>()

            init {
                orientation = VERTICAL
                val padding = (16 * resources.displayMetrics.density).toInt()
                setPaddingRelative(padding, padding, padding, padding)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                val owner = findViewTreeLifecycleOwner() ?: return
                attachmentOwnerLifecycle = owner.lifecycle
                collection = owner.lifecycleScope.launch {
                    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        viewModel.state.map { it.attachments }.distinctUntilChanged().collect { items ->
                            // Resolve every original before any view mutation. Reuse an unchanged
                            // pair only on exact identities, not AttachmentUiItem/Part equality.
                            var matched = 0
                            val bindings = items.mapNotNull { attachment ->
                                val info = readerAttachmentsByKey[AttachmentMatchKey(attachment.id.uri, attachment.part)]
                                    ?: return@mapNotNull null
                                val old = renderedBindings.getOrNull(matched++)
                                if (old != null && old.first === attachment && old.second === info) old else attachment to info
                            }
                            bindings.forEachIndexed { index, (attachment, info) ->
                                val previous = renderedBindings.getOrNull(index)
                                if (index < childCount && previous != null && previous.first == attachment && previous.second === info) {
                                    return@forEachIndexed
                                }
                                if (index < childCount) {
                                    retireAttachmentChild(getChildAt(index))
                                    removeViewAt(index)
                                }
                                // Capture this original and callback; retired cards cannot redirect to a new render.
                                val callback = attachmentCallback
                                val card = AttachmentCard(context, attachment) { open ->
                                    if (info.hasReaderActions && readerAttachments.any { it === info }) {
                                        if (open) callback?.onViewAttachment(info) else callback?.onSaveAttachment(info)
                                    }
                                }
                                addView(card, index, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (index > 0) topMargin = (8 * resources.displayMetrics.density).toInt()
                                })
                            }
                            while (childCount > bindings.size) {
                                retireAttachmentChild(getChildAt(childCount - 1))
                                removeViewAt(childCount - 1)
                            }
                            renderedBindings = bindings
                        }
                    }
                }
            }

            override fun onDetachedFromWindow() {
                collection?.cancel()
                collection = null
                super.onDetachedFromWindow()
            }
        })
    }

    /** Retire native attachment controls when their logical item is removed, not on transient detach. */
    private fun retireAttachmentChildren(parent: ViewGroup) {
        for (index in 0 until parent.childCount) {
            retireAttachmentChild(parent.getChildAt(index))
        }
    }

    private fun retireAttachmentChild(child: View) {
        if (child is AutoCloseable) child.close()
        else if (child is ViewGroup) retireAttachmentChildren(child)
    }

    internal fun release() {
        releaseColorHeight()
        if (!step(DocumentEvent.Close)) return
        binding = null
        onImageConsentChanged = null
        removeCallbacks(presentDocumentFailure)
        onDocumentLoadFailed = null
        pauseFrame()
        armFrame = null
        onDocumentInvalidated = null
        selectedForPresentation = { false }
        exposedForPresentation = { false }
        selectedWindowVisible = { false }
        onEmptyWindowFrame = null
        nativeBody?.let { body ->
            body.setLinkListener(null)
            body.setContentTargetListener(null)
            body.extendedTarget = null
            body.removeOnAttachStateChangeListener(frameAttachment)
            removeView(body)
            bodyPool?.release(body) ?: body.retire()
            bodyPool = null
            nativeBody = null
        }
        clearMessageBindings()
        attachmentCallback = null
        pendingAttachmentRender = null
        onDocumentReadyForDraw = null
        onBodyDrawn = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!released && currentHtmlText != null) {
            bindUnsignedDividerPalette()
            // Reproject theme defaults from the new reader window while preserving its image decision.
            refreshDisplayedContent()
        }
    }

    private fun clearMessageBindings() {
        contextActions?.close()
        contextActions = null
        attachmentReaderViewModel = null
        attachmentOwnerLifecycle = null
        readerAttachments.clear()
        readerAttachmentsByKey = emptyMap()
        retireAttachmentChildren(attachmentsContainer)
        attachmentsContainer.removeAllViews()

        currentHtmlText = null
        displayedMessage = null
        currentAttachmentResolver = null
    }

    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        // A late download must not update a later render, even if its URI or nullable Part matches.
        if (!attachment.hasReaderActions || !attachment.isContentAvailable) return
        if (readerAttachments.none { it === attachment }) return
        val lifecycle = attachmentOwnerLifecycle ?: findViewTreeLifecycleOwner()?.lifecycle
        if (lifecycle?.currentState == Lifecycle.State.DESTROYED) return
        attachmentReaderViewModel?.event(MessageReaderViewContract.Event.RefreshAttachment(attachment))
    }

    private class AttachmentMatchKey(private val uri: String, private val part: Part?) {
        override fun equals(other: Any?): Boolean =
            other is AttachmentMatchKey && uri == other.uri && part === other.part

        override fun hashCode(): Int = 31 * uri.hashCode() + System.identityHashCode(part)
    }

    // Wire ordinals match reader_session::content. Resource resolution and
    // platform effects stay in this view, not in the shared command planner.
    private enum class Action(val label: Int, val icon: Int) {
        NONE(0, 0),
        OPEN(R.string.webview_contextmenu_link_view_action, R.drawable.ic_link),
        SHARE(R.string.webview_contextmenu_link_share_action, R.drawable.ic_share),
        COPY_LINK(R.string.webview_contextmenu_link_copy_action, R.drawable.ic_content_copy),
        COPY_TEXT(R.string.webview_contextmenu_link_text_copy_action, R.drawable.ic_content_copy),
        VIEW_IMAGE(R.string.webview_contextmenu_image_view_action, R.drawable.ic_image),
        DOWNLOAD(R.string.webview_contextmenu_image_download_action, R.drawable.ic_download),
        COPY_IMAGE(R.string.webview_contextmenu_image_copy_action, R.drawable.ic_content_copy),
        VIEW_PART(R.string.webview_contextmenu_image_view_action, R.drawable.ic_image),
        SAVE_PART(R.string.webview_contextmenu_image_save_action, R.drawable.ic_download),
        DIAL(R.string.webview_contextmenu_phone_call_action, android.R.drawable.ic_menu_call),
        ADD_PHONE(R.string.webview_contextmenu_phone_save_action, R.drawable.ic_person_add),
        COPY_PHONE(R.string.webview_contextmenu_phone_copy_action, R.drawable.ic_content_copy),
        SEND(R.string.webview_contextmenu_email_send_action, R.drawable.ic_mail),
        ADD_EMAIL(R.string.webview_contextmenu_email_save_action, R.drawable.ic_person_add),
        COPY_EMAIL(R.string.webview_contextmenu_email_copy_action, R.drawable.ic_content_copy),
    }

    private fun action(plan: Int, id: Int) = if (id in 1..7) Action.entries[(plan ushr ((id - 1) * 4)) and 15] else Action.NONE
}
