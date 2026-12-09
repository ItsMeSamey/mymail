package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody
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
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.AttachmentCard
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.smallthingz.ui.NativeWindowBackdrop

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
    private var nativeDocumentGeneration: Long? = null
    private lateinit var attachmentsContainer: ViewGroup
    private var unsignedTextDivider: View? = null

    private var released = false
    private var documentGeneration = 0L
    private var failedDocumentGeneration: Long? = null
    private val presentDocumentFailure = Runnable {
        if (!released && failedDocumentGeneration == documentGeneration && isAttachedToWindow && selectedForPresentation()) {
            failedDocumentGeneration = null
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

    @get:JvmName("hasHiddenExternalImages")
    var hasHiddenExternalImages = false
        private set

    public override fun onFinishInflate() {
        super.onFinishInflate()

        layoutInflater = LayoutInflater.from(context)

        attachmentsContainer = findViewById(R.id.attachments_container)
    }

    private val frameAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = resumeFrame()
        override fun onViewDetachedFromWindow(view: View) {
            if (extendedActive) {
                extendedActive = false
                nativeDocumentGeneration = null
                nativeBody?.cancelExtended()
            }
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
        val menu = ContentActionMenu(context)
        val uri = link?.let(Uri::parse)
        if (image != null) {
            createImageMenu(menu, image)
            createLinkMenu(menu, link, showCopyLinkTextItem = false)
        } else {
            when (uri?.scheme?.lowercase()) {
                "tel" -> createPhoneNumberMenu(menu, uri.schemeSpecificPart)
                "mailto" -> createEmailMenu(menu, MailTo.primaryRecipient(uri))
                else -> createLinkMenu(menu, link, nativeLinkText = linkText)
            }
        }
        return menu.takeIf { it.size() != 0 }
    }

    private fun createLinkMenu(
        menu: ContentActionMenu,
        linkUrl: String?,
        showCopyLinkTextItem: Boolean = true,
        nativeLinkText: String? = null,
    ) {
        if (linkUrl == null) return

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (item.itemId) {
                MENU_ITEM_LINK_VIEW -> {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(linkUrl))
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_LINK_SHARE -> {
                    IntentBuilder(context)
                        .setType("text/plain")
                        .setText(linkUrl)
                        .startChooser()
                }

                MENU_ITEM_LINK_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_link_clipboard_label)
                    clipboardManager.setPrimaryClip(ClipData.newPlainText(label, linkUrl))
                }

                MENU_ITEM_LINK_TEXT_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_link_clipboard_label)
                    nativeLinkText?.let { clipboardManager.setPrimaryClip(ClipData.newPlainText(label, it)) }
                }
            }
            true
        }

        menu.setHeading(linkUrl)

        if (!linkUrl.startsWith("file:")) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_LINK_VIEW,
                MENU_ITEM_LINK_VIEW,
                context.getString(R.string.webview_contextmenu_link_view_action),
            ).setIcon(R.drawable.ic_link).setOnMenuItemClickListener(listener)
        }

        menu.add(
            Menu.NONE,
            MENU_ITEM_LINK_SHARE,
            MENU_ITEM_LINK_SHARE,
            context.getString(R.string.webview_contextmenu_link_share_action),
        ).setIcon(R.drawable.ic_share).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_LINK_COPY,
            MENU_ITEM_LINK_COPY,
            context.getString(R.string.webview_contextmenu_link_copy_action),
        ).setIcon(R.drawable.ic_content_copy).setOnMenuItemClickListener(listener)

        if (showCopyLinkTextItem && !nativeLinkText.isNullOrEmpty()) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_LINK_TEXT_COPY,
                MENU_ITEM_LINK_TEXT_COPY,
                context.getString(R.string.webview_contextmenu_link_text_copy_action),
            ).setIcon(R.drawable.ic_content_copy).setOnMenuItemClickListener(listener)
        }
    }

    private fun createImageMenu(menu: ContentActionMenu, imageUrl: String?) {
        if (imageUrl == null) return

        val imageUri = Uri.parse(imageUrl)
        val attachmentViewInfo = if (imageUri.scheme.equals("cid", ignoreCase = true)) {
            resolveCidImage(imageUri) ?: return
        } else {
            null
        }
        val inlineImage = attachmentViewInfo != null

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            val attachmentCallback = checkNotNull(attachmentCallback)

            when (item.itemId) {
                MENU_ITEM_IMAGE_VIEW -> {
                    if (inlineImage) {
                        attachmentCallback.onViewAttachment(attachmentViewInfo)
                    } else {
                        val intent = Intent(Intent.ACTION_VIEW, imageUri)
                        startActivityIfAvailable(context, intent)
                    }
                }

                MENU_ITEM_IMAGE_SAVE -> {
                    if (inlineImage) {
                        attachmentCallback.onSaveAttachment(attachmentViewInfo)
                    } else {
                        downloadImage(imageUri)
                    }
                }

                MENU_ITEM_IMAGE_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_image_clipboard_label)
                    clipboardManager.setPrimaryClip(ClipData.newPlainText(label, imageUri.toString()))
                }
            }
            true
        }

        if (inlineImage || imageUri.scheme.equals("data", ignoreCase = true)) {
            menu.setHeading(context.getString(R.string.webview_contextmenu_image_title))
        } else {
            menu.setHeading(imageUrl)
        }

        menu.add(
            Menu.NONE,
            MENU_ITEM_IMAGE_VIEW,
            MENU_ITEM_IMAGE_VIEW,
            context.getString(R.string.webview_contextmenu_image_view_action),
        ).setIcon(R.drawable.ic_image).setOnMenuItemClickListener(listener)

        if (inlineImage || imageUri.scheme?.lowercase() in supportedDownloadUriSchemes) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_IMAGE_SAVE,
                MENU_ITEM_IMAGE_SAVE,
                if (inlineImage) {
                    context.getString(R.string.webview_contextmenu_image_save_action)
                } else {
                    context.getString(R.string.webview_contextmenu_image_download_action)
                },
            ).setIcon(R.drawable.ic_download).setOnMenuItemClickListener(listener)
        }

        if (!inlineImage) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_IMAGE_COPY,
                MENU_ITEM_IMAGE_COPY,
                context.getString(R.string.webview_contextmenu_image_copy_action),
            ).setIcon(R.drawable.ic_content_copy).setOnMenuItemClickListener(listener)
        }
    }

    private fun createPhoneNumberMenu(menu: ContentActionMenu, phoneNumber: String?) {
        if (phoneNumber == null) return

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (item.itemId) {
                MENU_ITEM_PHONE_CALL -> {
                    val uri = Uri.parse("tel:" + phoneNumber)
                    val intent = Intent(Intent.ACTION_VIEW, uri)
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_PHONE_SAVE -> {
                    val intent = ContactIntentHelper.getAddPhoneContactIntent(phoneNumber)
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_PHONE_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_phone_clipboard_label)
                    clipboardManager.setPrimaryClip(ClipData.newPlainText(label, phoneNumber))
                }
            }
            true
        }

        menu.setHeading(phoneNumber)

        menu.add(
            Menu.NONE,
            MENU_ITEM_PHONE_CALL,
            1,
            context.getString(R.string.webview_contextmenu_phone_call_action),
        ).setIcon(android.R.drawable.ic_menu_call).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_PHONE_SAVE,
            2,
            context.getString(R.string.webview_contextmenu_phone_save_action),
        ).setIcon(R.drawable.ic_person_add).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_PHONE_COPY,
            3,
            context.getString(R.string.webview_contextmenu_phone_copy_action),
        ).setIcon(R.drawable.ic_content_copy).setOnMenuItemClickListener(listener)
    }

    private fun createEmailMenu(menu: ContentActionMenu, email: String?) {
        if (email == null) return

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (item.itemId) {
                MENU_ITEM_EMAIL_SEND -> {
                    val uri = Uri.fromParts("mailto", email, null)
                    val intent = Intent(Intent.ACTION_VIEW, uri)
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_EMAIL_SAVE -> {
                    val intent = ContactIntentHelper.getAddEmailContactIntent(
                        Address(email),
                    )
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_EMAIL_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_email_clipboard_label)
                    clipboardManager.setPrimaryClip(ClipData.newPlainText(label, email))
                }
            }
            true
        }

        menu.setHeading(email)

        menu.add(
            Menu.NONE,
            MENU_ITEM_EMAIL_SEND,
            1,
            context.getString(R.string.webview_contextmenu_email_send_action),
        ).setIcon(R.drawable.ic_mail).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_EMAIL_SAVE,
            2,
            context.getString(R.string.webview_contextmenu_email_save_action),
        ).setIcon(R.drawable.ic_person_add).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_EMAIL_COPY,
            3,
            context.getString(R.string.webview_contextmenu_email_copy_action),
        ).setIcon(R.drawable.ic_content_copy).setOnMenuItemClickListener(listener)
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

    private var allowSelectedRemoteImages = false
    private var usesHtmlPresentation = false

    internal var containsRemoteImages = false
        private set

    internal val showingRemoteImages get() = allowSelectedRemoteImages

    fun hidePictures() {
        if (released || readableOnly || !usesHtmlPresentation || !allowSelectedRemoteImages) return
        allowSelectedRemoteImages = false
        // The same rendering entry point retires the resolver and extended surface before remounting blocked.
        refreshDisplayedContent()
        updateHiddenImages(true)
    }

    fun showPictures() {
        if (released || readableOnly) return
        nativeBody?.forgetSelectedProjection()
        allowSelectedRemoteImages = true
        nativeBody?.showPictures()
        updateHiddenImages(false)
    }

    private fun updateHiddenImages(hidden: Boolean, hasRemote: Boolean = hidden || containsRemoteImages) {
        if (hasHiddenExternalImages == hidden && containsRemoteImages == hasRemote) return
        containsRemoteImages = hasRemote
        hasHiddenExternalImages = hidden
        onImageConsentChanged?.invoke()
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
        usesHtmlPresentation = !renderPlainFormat
        this.attachmentCallback = attachmentCallback

        val messageText = if (!renderPlainFormat) {
            messageViewInfo.text
        } else {
            messageViewInfo.textPlainFormatted?.let(displayHtml::wrapPlainTextForReader)
        }

        readerAttachments += messageViewInfo.attachments.orEmpty()
        readerAttachments += messageViewInfo.extraAttachments.orEmpty()

        if (!renderPlainFormat && messageViewInfo.hasExternalImages) {
            containsRemoteImages = true
            if (allowRemotePictures()) {
                allowSelectedRemoteImages = true
            } else {
                hasHiddenExternalImages = true
            }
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

    private enum class FrameSurface { BODY, ATTACHMENTS, EMPTY_WINDOW }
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

    private var extendedRequest: (() -> Unit)? = null
    private var extendedActive = false
    private var extendedPaused = false

    internal fun pauseExtendedDocument() {
        extendedPaused = true
        if (extendedActive) {
            extendedActive = false
            nativeDocumentGeneration = null
            nativeBody?.cancelExtended()
        }
    }

    internal fun resumeExtendedDocument() {
        extendedPaused = false
    }

    private fun mayMountExtended() = !released && !extendedPaused && isAttachedToWindow && selectedForPresentation()
    private fun mountExtendedIfSelected() {
        if (!extendedActive && mayMountExtended()) extendedRequest?.invoke()
    }

    internal fun resumeFrame() {
        mountExtendedIfSelected()
        if (failedDocumentGeneration != null) {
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
        extendedRequest = null
        extendedActive = false
        pauseFrame()
        armFrame = null
        onDocumentInvalidated?.invoke()
        val htmlText = checkNotNull(currentHtmlText)
        val generation = ++documentGeneration
        failedDocumentGeneration = null
        removeCallbacks(presentDocumentFailure)
        contextActions?.close()
        contextActions = null
        fun isCurrent() = !released && documentGeneration == generation
        val body = checkNotNull(nativeBody)
        nativeDocumentGeneration = null
        val config = webViewConfigProvider.current()
        body.retireForSelected()
        if (originalColors) body.configure(config, true) else body.configure(config)
        body.picturesBlocked = {
            if (isCurrent() && !allowSelectedRemoteImages) updateHiddenImages(true)
        }
        val info = checkNotNull(displayedMessage)
        body.selectedProjectionOwner = selectedProjectionOwner(info, htmlText, config)
        fun finish(error: Throwable?) {
            if (!isCurrent()) return
            releaseColorHeight()
            if (error != null) {
                failedDocumentGeneration = generation
                resumeFrame()
                return
            }
            nativeDocumentGeneration = generation
            rememberCurrentProjection()
            onDocumentReadyForDraw?.invoke()
            armSelectedFrame(body, { isCurrent() && nativeDocumentGeneration == generation }, readerQaTrace)
        }
        fun deferFallback() {
            extendedActive = false
            body.cancelExtended()
        }
        var readableRequested = false
        fun useReadable() {
            if (!isCurrent() || readableRequested) return
            readableRequested = true
            body.forgetSelectedProjection()
            readableOnly = true
            if (nativeDocumentGeneration == generation) {
                pauseFrame()
                armFrame = null
                nativeDocumentGeneration = null
                onDocumentInvalidated?.invoke()
            }
            body.cancelExtended()
            body.clearMessage()
            updateHiddenImages(false, hasRemote = false)
            extendedActive = false
            extendedRequest = {
                extendedActive = true
                val readable = info.textPlainFormatted?.takeIf { info.hasOriginalPlainText && it.isNotBlank() }
                    ?: info.text ?: htmlText
                body.displayReadable(readable, config, ::mayMountExtended, ::deferFallback) { finish(null) }
            }
            mountExtendedIfSelected()
        }
        if (readableOnly) {
            useReadable()
            return
        }
        fun showUnsupportedTable(error: org.smallthingz.blitz.UnsupportedDocumentException) {
            if (!isCurrent()) return
            body.onWindowedNativeTableLost = null
            body.nativeTableSelected = null
            if (nativeDocumentGeneration == generation) {
                pauseFrame()
                armFrame = null
                nativeDocumentGeneration = null
                onDocumentInvalidated?.invoke()
            }
            // This native request cannot succeed on resize, even if the page is temporarily unselected.
            body.clearMessage()
            extendedRequest = {
                extendedActive = true
                body.displayExtended(
                    htmlText, config, currentAttachmentResolver, { ReaderImageDocument.cacheKey(info) },
                    allowSelectedRemoteImages, ::mayMountExtended, ::deferFallback, ::useReadable,
                    boundedTable = error.isInteractiveTableBudget,
                ) { failure ->
                    when {
                        failure == null -> finish(null)
                        failure is java.io.IOException || failure is android.util.AndroidRuntimeException -> useReadable()
                        else -> finish(failure)
                    }
                }
            }
            mountExtendedIfSelected()
        }
        body.nativeTableSelected = ::mayMountExtended
        body.onWindowedNativeTableLost = ::showUnsupportedTable
        body.nextSelectedProjectionTrace = readerQaTrace
        body.display(htmlText, currentAttachmentResolver, { ReaderImageDocument.cacheKey(info) }, allowSelectedRemoteImages) { error ->
            if (isCurrent() && error is org.smallthingz.blitz.UnsupportedDocumentException) {
                showUnsupportedTable(error)
            } else {
                finish(error)
            }
        }
    }

    private fun armSelectedFrame(
        renderer: View,
        ownsDocument: () -> Boolean,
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
                fun nativeOnly() = hasCards && renderer.isLaidOut && !renderer.isLayoutRequested &&
                    renderer.width > 0 && renderer.height == 0
                fun ownsSurface() = ownsDocument() && selectedForPresentation() && exposedForPresentation() &&
                    renderer.windowToken === window && renderer.viewTreeObserver === observer &&
                    renderer.windowVisibility == VISIBLE && renderer.isShown && renderer.hasWindowFocus()
                fun eligible() = active && ownsSurface()
                var emptyWindowReported = false
                fun surface(): FrameSurface? {
                    if (!eligible()) return null
                    if (renderer.getGlobalVisibleRect(bounds)) return FrameSurface.BODY
                    if (!renderer.isLaidOut || renderer.isLayoutRequested || renderer.width <= 0 ||
                        renderer.height != 0) return null
                    if (!hasCards) {
                        return if (!emptyWindowReported && selectedWindowVisible()) FrameSurface.EMPTY_WINDOW else null
                    }
                    if (pendingAttachmentRender != null || attachmentsContainer.childCount == 0 ||
                        !attachmentsContainer.isShown || !attachmentsContainer.getGlobalVisibleRect(bounds)) return null
                    val info = displayedMessage ?: return null
                    if (info.hasNoViewableBodyParts) return FrameSurface.ATTACHMENTS
                    if (emptyWindowReported || !selectedWindowVisible()) return null
                    val empty = when (info.emptyBodyEvidence) {
                        ReaderEmptyBody.EMPTY_PLAIN -> true
                        ReaderEmptyBody.EMPTY_HTML -> usesHtmlPresentation
                        ReaderEmptyBody.REMOTE_IMAGES_ONLY ->
                            usesHtmlPresentation && hasHiddenExternalImages && !allowSelectedRemoteImages
                        else -> false
                    }
                    return if (empty) FrameSurface.EMPTY_WINDOW else null
                }
                var seedPosted = false
                fun seedNativeCards() {
                    // Mount the attachment rows, then fence their actual viewport.
                    if (seedPosted || pendingAttachmentRender == null || !eligible() || !nativeOnly()) return
                    seedPosted = true
                    main.post {
                        seedPosted = false
                        if (eligible() && nativeOnly()) {
                            val render = pendingAttachmentRender
                            pendingAttachmentRender = null
                            render?.invoke()
                            renderer.invalidate()
                        }
                    }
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
                        if (!hasCards) {
                            val render = pendingAttachmentRender
                            pendingAttachmentRender = null
                            render?.invoke()
                        }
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
                    val render = pendingAttachmentRender
                    pendingAttachmentRender = null
                    render?.invoke()
                    if (ownsDocument() && selectedForPresentation()) onBodyDrawn?.invoke()
                    trace?.mark("selected-body-followup-complete")
                }
                var armedSurface: FrameSurface? = null
                val beforeDraw = android.view.ViewTreeObserver.OnPreDrawListener {
                    seedNativeCards()
                    if (Build.VERSION.SDK_INT >= 29 && hardware) {
                        val current = surface()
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
                    seedNativeCards()
                    val current = surface()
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
                            val bindings = items.mapNotNull { attachment ->
                                readerAttachmentsByKey[AttachmentMatchKey(attachment.id.uri, attachment.part)]
                                    ?.let { attachment to it }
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
                                val card = AttachmentCard(
                                    context = context,
                                    attachment = attachment,
                                    onClick = {
                                        if (info.hasReaderActions && readerAttachments.any { it === info }) {
                                            callback?.onViewAttachment(info)
                                        }
                                    },
                                    onDownloadClick = {
                                        if (info.hasReaderActions && readerAttachments.any { it === info }) {
                                            if (attachment.encrypted) callback?.onViewAttachment(info)
                                            else callback?.onSaveAttachment(info)
                                        }
                                    },
                                )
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
        if (released) return
        released = true
        extendedRequest = null
        extendedActive = false
        onImageConsentChanged = null
        failedDocumentGeneration = null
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
            nativeDocumentGeneration = null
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

    private class ContentActionMenu(context: Context) : MenuBuilder(context) {
        fun setHeading(label: String) {
            removeItem(HEADING_ITEM)
            add(Menu.NONE, HEADING_ITEM, 0, label).isEnabled = false
        }
    }

    companion object {
        private const val HEADING_ITEM = Int.MAX_VALUE
        private const val MENU_ITEM_LINK_VIEW = Menu.FIRST
        private const val MENU_ITEM_LINK_SHARE = Menu.FIRST + 1
        private const val MENU_ITEM_LINK_COPY = Menu.FIRST + 2
        private const val MENU_ITEM_LINK_TEXT_COPY = Menu.FIRST + 3
        private const val MENU_ITEM_IMAGE_VIEW = Menu.FIRST + 4
        private const val MENU_ITEM_IMAGE_SAVE = Menu.FIRST + 5
        private const val MENU_ITEM_IMAGE_COPY = Menu.FIRST + 6
        private const val MENU_ITEM_PHONE_CALL = Menu.FIRST
        private const val MENU_ITEM_PHONE_SAVE = Menu.FIRST + 1
        private const val MENU_ITEM_PHONE_COPY = Menu.FIRST + 2
        private const val MENU_ITEM_EMAIL_SEND = Menu.FIRST
        private const val MENU_ITEM_EMAIL_SAVE = Menu.FIRST + 1
        private const val MENU_ITEM_EMAIL_COPY = Menu.FIRST + 2

        // DownloadManager only supports http and https URIs
        private val supportedDownloadUriSchemes = setOf("http", "https")
    }
}
