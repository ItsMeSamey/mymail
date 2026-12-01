package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import android.annotation.SuppressLint
import android.app.DownloadManager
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
import android.webkit.WebView
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import android.webkit.WebView.HitTestResult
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.smallthings.email.legacy.helper.ClipboardManager
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.ReaderImagePlan
import app.smallthings.email.legacy.view.ReaderWorkerProjection
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.android.contact.ContactIntentHelper
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.AttachmentCard
import org.smallthingz.blitz.EmailHtmlView
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.graphics.NoiseDrawable

private val unsignedDividerStripes = intArrayOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)

@SuppressLint("RestrictedApi") // AppCompat supplies only the menu model. NativeMailMenu owns the window.
class MessageContainerView(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs),
    KoinComponent {

    private val displayHtml: DisplayHtml by inject(named("MessageView"))
    private val webViewConfigProvider: WebViewConfigProvider by inject()
    private val clipboardManager: ClipboardManager by inject()
    private val linkTextHandler: LinkTextHandler by inject()

    private lateinit var layoutInflater: LayoutInflater

    private var webPool: ReaderWebViewPool? = null
    internal var onDocumentReadyForDraw: (() -> Unit)? = null
    internal var onDocumentLoadFailed: (() -> Unit)? = null
    internal var onBodyDrawn: (() -> Unit)? = null
    internal var readerQaTrace: ReaderOpenQaTrace.Trace? = null
    private var pendingAttachmentRender: (() -> Unit)? = null
    private lateinit var messageContentView: MessageWebView
    private var nativeBody: NativeMessageBodyView? = null
    private var nativeDocumentGeneration: Long? = null
    private var waitingForSelectedFrame = false
    private lateinit var attachmentsContainer: ViewGroup
    private var unsignedTextDivider: View? = null

    private var released = false
    private var contextRequest = 0L
    private var documentGeneration = 0L
    private var failedDocumentGeneration: Long? = null
    private val presentDocumentFailure = Runnable {
        if (!released && failedDocumentGeneration == documentGeneration && isAttachedToWindow && selectedForPresentation()) {
            failedDocumentGeneration = null
            onDocumentLoadFailed?.invoke()
        }
    }
    internal var onImageConsentChanged: (() -> Unit)? = null
    private var cachePlanEnabled = false
    private var imagePlan: ReaderImagePlan? = null
    private var imagePreparation: Job? = null
    private var pendingImageDelivery: (() -> Unit)? = null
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
        override fun onViewDetachedFromWindow(view: View) = pauseFrame()
    }

    internal fun mountRenderer(selectedRenderer: ((ReaderWebViewPool, Context) -> MessageWebView?)? = null) {
        if (::messageContentView.isInitialized || nativeBody != null) return
        if (BuildConfig.NATIVE_MESSAGE_READER && android.os.Process.is64Bit() &&
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"
        ) {
            val body = NativeMessageBodyView(context).apply {
                id = R.id.message_content
                isSaveEnabled = false
                setLinkListener { url ->
                    if (ownsNativeDocument(this)) {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                        startActivityIfAvailable(context, intent)
                    }
                }
                setContentTargetListener { target -> showNativeContextActions(this, target) }
            }
            nativeBody = body
            body.addOnAttachStateChangeListener(frameAttachment)
            addView(body, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }
        val pool = ReaderWebViewPool.from(context)
        webPool = pool
        val adopted = pool?.let { selectedRenderer?.invoke(it, context) }
        waitingForSelectedFrame = adopted != null
        messageContentView = adopted ?: pool?.acquire(context) ?: MessageWebView(context)
        messageContentView.apply {
            id = R.id.message_content
            isSaveEnabled = false
            importantForAccessibility = if (waitingForSelectedFrame) {
                IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            } else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (!isInEditMode) {
                configure(webViewConfigProvider.createForMessageView())
                setReaderNetworkAllowed(false)
            }

            setOnLongClickListener { showContextActions(this) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                setOnContextClickListener { showContextActions(this) }
            }
            visibility = if (waitingForSelectedFrame) INVISIBLE else VISIBLE
        }
        messageContentView.addOnAttachStateChangeListener(frameAttachment)
        if (messageContentView.parent !== this) {
            addView(messageContentView, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun ownsNativeDocument(body: NativeMessageBodyView): Boolean =
        !released && nativeBody === body && nativeDocumentGeneration == documentGeneration &&
            body.isAttachedToWindow && body.isShown && body.hasWindowFocus() &&
            selectedForPresentation() &&
            findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun showNativeContextActions(body: NativeMessageBodyView, target: EmailHtmlView.ContentTarget): Boolean {
        if (!ownsNativeDocument(body)) return false
        val menu = ContentActionMenu(context)
        val image = target.imageSource?.takeUnless { it.startsWith("data:", ignoreCase = true) }
        val uri = target.link?.let(Uri::parse)
        if (image != null) {
            createImageMenu(menu, image)
            createLinkMenu(menu, null, target.link, showCopyLinkTextItem = false)
        } else {
            when (uri?.scheme?.lowercase()) {
                "tel" -> createPhoneNumberMenu(menu, uri.schemeSpecificPart)
                "mailto" -> createEmailMenu(menu, uri.schemeSpecificPart?.substringBefore('?'))
                else -> createLinkMenu(menu, null, target.link, nativeLinkText = target.linkText)
            }
        }
        if (menu.size() == 0) return false
        contextActions?.close()
        contextActions = NativeMailMenu(body, menu).also { it.show() }
        return true
    }

    private fun showContextActions(webView: MessageWebView): Boolean {
        if (!ownsContextAction(webView)) return false
        contextActions?.close()
        return contentActionsFor(webView) { menu ->
            if (ownsContextAction(webView)) {
                contextActions = NativeMailMenu(webView, menu).also { it.show() }
            }
        }
    }

    private fun ownsContextAction(webView: WebView): Boolean =
        !released && messageContentView === webView && messageContentView.committedReaderDocumentUrl != null &&
            webView.isAttachedToWindow && webView.isShown && webView.hasWindowFocus() &&
            findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    internal fun contentActionsFor(webView: WebView, deliver: (Menu) -> Unit): Boolean {
        val request = ++contextRequest
        val generation = documentGeneration
        val hitTestResult = webView.hitTestResult ?: return false
        val menu = ContentActionMenu(context)

        when (hitTestResult.type) {
            HitTestResult.SRC_ANCHOR_TYPE -> {
                createLinkMenu(menu, webView, linkUrl = hitTestResult.extra)
            }

            HitTestResult.IMAGE_TYPE -> {
                createImageMenu(menu, imageUrl = hitTestResult.extra)
            }

            HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                createImageMenu(menu, hitTestResult.extra)
                var completed = false
                fun finish(url: String?) {
                    if (completed || released || request != contextRequest || generation != documentGeneration) return
                    completed = true
                    createLinkMenu(menu, webView, url, showCopyLinkTextItem = false)
                    if (menu.size() > 0) deliver(menu)
                }
                val handler = Handler(Looper.getMainLooper()) { reply ->
                    finish(reply.data.getString("url")?.takeIf { it.isNotBlank() })
                    true
                }
                val fallback = Runnable { finish(null) }
                val reply = handler.obtainMessage()
                webView.requestFocusNodeHref(reply)
                handler.postDelayed(fallback, 350L)
                return true
            }

            HitTestResult.PHONE_TYPE -> {
                createPhoneNumberMenu(menu, phoneNumber = hitTestResult.extra)
            }

            HitTestResult.EMAIL_TYPE -> {
                createEmailMenu(menu, email = hitTestResult.extra)
            }
        }
        if (menu.size() == 0) return false
        deliver(menu)
        return true
    }

    private fun createLinkMenu(
        menu: ContentActionMenu,
        webView: WebView?,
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
                    clipboardManager.setText(label, linkUrl)
                }

                MENU_ITEM_LINK_TEXT_COPY -> {
                    if (webView == null) {
                        val label = context.getString(R.string.webview_contextmenu_link_clipboard_label)
                        nativeLinkText?.let { clipboardManager.setText(label, it) }
                    } else {
                        val request = contextRequest
                        val handler = Handler(Looper.getMainLooper()) { reply ->
                            if (request == contextRequest && generation == documentGeneration && ownsContextAction(webView)) {
                                linkTextHandler.handleMessage(reply)
                            }
                            true
                        }
                        webView.requestFocusNodeHref(handler.obtainMessage())
                    }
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
            ).setIcon(Icons.Outlined.Link).setOnMenuItemClickListener(listener)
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
        ).setIcon(Icons.Outlined.ContentCopy).setOnMenuItemClickListener(listener)

        if (showCopyLinkTextItem && (webView != null || !nativeLinkText.isNullOrEmpty())) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_LINK_TEXT_COPY,
                MENU_ITEM_LINK_TEXT_COPY,
                context.getString(R.string.webview_contextmenu_link_text_copy_action),
            ).setIcon(Icons.Outlined.ContentCopy).setOnMenuItemClickListener(listener)
        }
    }

    private fun createImageMenu(menu: ContentActionMenu, imageUrl: String?) {
        if (imageUrl == null) return

        val hit = Uri.parse(imageUrl)
        val original = if (hit.scheme == "cid") {
            imagePlan?.takeIf { it.currentFor(displayedMessage) }?.document?.cachedAliases?.get(hit.schemeSpecificPart)
        } else null
        val imageUri = original?.let(Uri::parse) ?: hit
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
                    clipboardManager.setText(label, imageUri.toString())
                }
            }
            true
        }

        if (inlineImage || imageUri.scheme.equals("data", ignoreCase = true)) {
            menu.setHeading(context.getString(R.string.webview_contextmenu_image_title))
        } else {
            menu.setHeading(original ?: imageUrl)
        }

        menu.add(
            Menu.NONE,
            MENU_ITEM_IMAGE_VIEW,
            MENU_ITEM_IMAGE_VIEW,
            context.getString(R.string.webview_contextmenu_image_view_action),
        ).setIcon(Icons.Outlined.Image).setOnMenuItemClickListener(listener)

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
            ).setIcon(Icons.Outlined.Download).setOnMenuItemClickListener(listener)
        }

        if (!inlineImage) {
            menu.add(
                Menu.NONE,
                MENU_ITEM_IMAGE_COPY,
                MENU_ITEM_IMAGE_COPY,
                context.getString(R.string.webview_contextmenu_image_copy_action),
            ).setIcon(Icons.Outlined.ContentCopy).setOnMenuItemClickListener(listener)
        }
    }

    private fun createPhoneNumberMenu(menu: ContentActionMenu, phoneNumber: String?) {
        if (phoneNumber == null) return

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (item.itemId) {
                MENU_ITEM_PHONE_CALL -> {
                    val uri = Uri.parse(WebView.SCHEME_TEL + phoneNumber)
                    val intent = Intent(Intent.ACTION_VIEW, uri)
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_PHONE_SAVE -> {
                    val intent = ContactIntentHelper.getAddPhoneContactIntent(phoneNumber)
                    startActivityIfAvailable(context, intent)
                }

                MENU_ITEM_PHONE_COPY -> {
                    val label = context.getString(R.string.webview_contextmenu_phone_clipboard_label)
                    clipboardManager.setText(label, phoneNumber)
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
        ).setIcon(Icons.Outlined.PersonAdd).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_PHONE_COPY,
            3,
            context.getString(R.string.webview_contextmenu_phone_copy_action),
        ).setIcon(Icons.Outlined.ContentCopy).setOnMenuItemClickListener(listener)
    }

    private fun createEmailMenu(menu: ContentActionMenu, email: String?) {
        if (email == null) return

        val generation = documentGeneration
        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released || generation != documentGeneration) return@OnMenuItemClickListener false
            when (item.itemId) {
                MENU_ITEM_EMAIL_SEND -> {
                    val uri = Uri.parse(WebView.SCHEME_MAILTO + email)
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
                    clipboardManager.setText(label, email)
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
        ).setIcon(Icons.Outlined.Mail).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_EMAIL_SAVE,
            2,
            context.getString(R.string.webview_contextmenu_email_save_action),
        ).setIcon(Icons.Outlined.PersonAdd).setOnMenuItemClickListener(listener)

        menu.add(
            Menu.NONE,
            MENU_ITEM_EMAIL_COPY,
            3,
            context.getString(R.string.webview_contextmenu_email_copy_action),
        ).setIcon(Icons.Outlined.ContentCopy).setOnMenuItemClickListener(listener)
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
        if (nativeBody != null) return nativeDocumentGeneration == documentGeneration && allowSelectedRemoteImages
        return messageContentView.committedReaderDocumentUrl != null &&
            !messageContentView.settings.blockNetworkLoads && !messageContentView.settings.blockNetworkImage
    }

    private var allowSelectedRemoteImages = false
    private var usesHtmlPresentation = false

    private fun setLoadPictures(enable: Boolean) {
        allowSelectedRemoteImages = enable
        if (nativeBody == null) messageContentView.setReaderNetworkAllowed(enable)
    }

    fun showPictures() {
        if (released) return
        setLoadPictures(true)
        nativeBody?.let { body ->
            body.showPictures()
            updateHiddenImages(false)
            return
        }
        if (pendingImageDelivery != null) {
            resumeFrame()
            return
        }
        if (imagePreparation != null) return
        val info = displayedMessage
        if (info != null && imagePlan?.currentFor(info) != true && prepareImagePlan(info)) return
        refreshDisplayedContent()
    }

    private fun updateHiddenImages(hidden: Boolean) {
        if (hasHiddenExternalImages == hidden) return
        hasHiddenExternalImages = hidden
        onImageConsentChanged?.invoke()
    }

    private fun prepareImagePlan(info: MessageViewInfo): Boolean {
        if (!cachePlanEnabled || !ReaderImagePlan.eligible(info)) return false
        val owner = findViewTreeLifecycleOwner() ?: return false
        val app = context.applicationContext
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val approved = allowSelectedRemoteImages
        imagePreparation = owner.lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                try {
                    ReaderImagePlan.prepare(app, info, generation, approved)
                } catch (_: RuntimeException) {
                    null
                }
            }
            imagePreparation = null
            if (released || displayedMessage !== info) return@launch
            fun deliver() {
                if (released || displayedMessage !== info || !selectedForPresentation()) return
                imagePlan = prepared?.takeIf { it.currentFor(info) }
                // Permission may have changed while the worker was checking an empty cache.
                if (!approved && allowSelectedRemoteImages && imagePlan == null && prepareImagePlan(info)) return
                updateHiddenImages(!allowSelectedRemoteImages && imagePlan?.allExternalImagesCached != true)
                refreshDisplayedContent()
            }
            if (selectedForPresentation()) deliver() else pendingImageDelivery = ::deliver
        }
        return true
    }

    internal fun displayMessageViewContainer(
        messageViewInfo: MessageViewInfo,
        renderPlainFormat: Boolean,
        allowRemotePictures: () -> Boolean,
        hideUnsignedTextDivider: Boolean,
        attachmentCallback: AttachmentViewCallback?,
        messageReaderViewModel: MessageReaderViewContract.ViewModel<Part>,
        projection: ReaderWorkerProjection.Prepared? = null,
        selectedImages: Boolean = false,
    ) {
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
            if (allowRemotePictures()) {
                setLoadPictures(true)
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
        cachePlanEnabled = selectedImages && nativeBody == null && !renderPlainFormat
        imagePlan = projection?.images?.takeIf { cachePlanEnabled && it.currentFor(messageViewInfo) }
        if (imagePlan?.allExternalImagesCached == true) updateHiddenImages(false)
        if (nativeBody == null) {
            messageContentView.onReaderImageMissing = {
                if (!released && !allowSelectedRemoteImages && selectedForPresentation()) updateHiddenImages(true)
            }
        }
        if ((projection == null || allowSelectedRemoteImages && imagePlan == null) && prepareImagePlan(messageViewInfo)) return
        refreshDisplayedContent(projection)
    }

    private fun bindUnsignedDividerPalette() {
        val divider = unsignedTextDivider ?: return
        if (!divider.isVisible) return
        val colors = context.nativeColorScheme()
        for (id in unsignedDividerStripes) {
            val stripe = divider.findViewById<View>(id)
            val retained = stripe.background as? NoiseDrawable
            if (retained == null) {
                stripe.background = NativeForeground.foregroundBackground(colors.pageControls, colors.error)
            } else {
                NativeForeground.bindForegroundBackground(retained, colors.pageControls, colors.error)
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
        disarmFrame?.invoke()
        disarmFrame = null
    }

    internal fun resumeFrame() {
        if (pendingImageDelivery != null && selectedForPresentation()) {
            val deliver = pendingImageDelivery
            pendingImageDelivery = null
            deliver?.invoke()
        }
        recoverStaleImageConsent()
        if (failedDocumentGeneration != null) {
            removeCallbacks(presentDocumentFailure)
            post(presentDocumentFailure)
            return
        }
        if (disarmFrame == null && selectedForPresentation()) armFrame?.invoke()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) recoverStaleImageConsent()
    }

    private fun recoverStaleImageConsent() {
        val plan = imagePlan ?: return
        if (!released && !allowSelectedRemoteImages && !plan.currentFor(displayedMessage)) {
            imagePlan = null
            updateHiddenImages(true)
        }
    }

    private fun refreshDisplayedContent(projection: ReaderWorkerProjection.Prepared? = null) {
        if (imagePreparation != null || pendingImageDelivery != null) return
        pauseFrame()
        armFrame = null
        onDocumentInvalidated?.invoke()
        val plan = imagePlan?.takeIf { it.currentFor(displayedMessage) }
        val htmlText = if (plan != null && !allowSelectedRemoteImages) plan.cacheOnlySource else checkNotNull(currentHtmlText)
        val generation = ++documentGeneration
        failedDocumentGeneration = null
        removeCallbacks(presentDocumentFailure)
        contextActions?.close()
        contextActions = null
        fun isCurrent() = !released && documentGeneration == generation
        nativeBody?.let { body ->
            nativeDocumentGeneration = null
            val config = webViewConfigProvider.createForMessageView()
            body.retire()
            body.configure(config.useDarkMode, config.textZoom)
            body.picturesBlocked = {
                if (isCurrent() && !allowSelectedRemoteImages) updateHiddenImages(true)
            }
            val info = checkNotNull(displayedMessage)
            body.display(htmlText, currentAttachmentResolver, { ReaderImagePlan.cacheKey(info) }, allowSelectedRemoteImages) { error ->
                if (!isCurrent()) return@display
                if (error != null) {
                    failedDocumentGeneration = generation
                    resumeFrame()
                    return@display
                }
                nativeDocumentGeneration = generation
                onDocumentReadyForDraw?.invoke()
                armSelectedFrame(body, { isCurrent() && nativeDocumentGeneration == generation }, readerQaTrace)
            }
            return
        }
        messageContentView.onReaderDocumentFailure = {
            if (isCurrent()) {
                failedDocumentGeneration = generation
                // Let binding finish before replacing its view. Reselection or reattachment retries delivery.
                resumeFrame()
            }
        }
        val trace = readerQaTrace
        trace?.mark("document-bind-start")
        var dispatchReturned = false
        var promotedDuringBind = false
        val onCommit: () -> Unit = committed@{
            if (!isCurrent()) return@committed
            val committedUrl = messageContentView.committedReaderDocumentUrl ?: return@committed
            fun ownsDocument() = isCurrent() && messageContentView.committedReaderDocumentUrl == committedUrl
            if (!dispatchReturned && messageContentView.confirmingPlainPromotion) {
                promotedDuringBind = true
                trace?.mark("selected-existing-document-scheduled")
            }
            trace?.mark(if (messageContentView.confirmingPlainPromotion) "selected-existing-document" else "matching-document-commit")
            // The visual fence includes the committed DOM without waiting for remote resource completion.
            messageContentView.postVisualStateCallback(generation, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (requestId != generation || !ownsDocument()) return
                    val promoted = messageContentView.confirmingPlainPromotion
                    if (messageContentView.promotionInvalidated()) {
                        trace?.mark("selected-existing-document-fence-rejected")
                        refreshDisplayedContent()
                        return
                    }
                    if (promoted) trace?.mark("selected-existing-document-fence")
                    if (waitingForSelectedFrame) {
                        waitingForSelectedFrame = false
                        messageContentView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        messageContentView.visibility = VISIBLE
                    }
                    onDocumentReadyForDraw?.invoke()
                    trace?.documentFence(messageContentView, ::ownsDocument)
                    armSelectedFrame(messageContentView, ::ownsDocument, trace)
                }
            })
        }
        if (projection == null) {
            messageContentView.displayReaderDocument(htmlText, currentAttachmentResolver, plan?.document, onCommit)
        } else {
            messageContentView.displayPreparedReaderDocument(
                htmlText, currentAttachmentResolver, projection, trace, plan?.document, onCommit,
            )
        }
        dispatchReturned = true
        if (!promotedDuringBind) {
            trace?.mark(if (messageContentView.schedulingPlainPromotion) "selected-existing-document-scheduled" else "document-load-dispatched")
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
                fun eligible() = active && ownsDocument() && selectedForPresentation() && exposedForPresentation() &&
                    renderer.windowToken === window && renderer.viewTreeObserver === observer &&
                    renderer.windowVisibility == VISIBLE && renderer.isShown && renderer.hasWindowFocus()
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
                    // No drawable WebView area. Mount the native rows, then fence their actual viewport.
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
                        trace?.mark(if (hardware) "selected-frame-commit-validated" else "selected-draw-traversal-validated")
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
        if (released) return
        released = true
        imagePreparation?.cancel()
        imagePreparation = null
        pendingImageDelivery = null
        imagePlan = null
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
            body.removeOnAttachStateChangeListener(frameAttachment)
            body.retire()
            removeView(body)
            nativeBody = null
            clearMessageBindings()
            attachmentCallback = null
            pendingAttachmentRender = null
            onDocumentReadyForDraw = null
            onBodyDrawn = null
            return
        }
        if (!::messageContentView.isInitialized) return
        messageContentView.onReaderDocumentFailure = null
        clearMessageBindings()
        attachmentCallback = null
        messageContentView.setOnLongClickListener(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) messageContentView.setOnContextClickListener(null)
        messageContentView.removeOnAttachStateChangeListener(frameAttachment)
        removeView(messageContentView)
        val pool = webPool
        webPool = null
        pendingAttachmentRender = null
        onDocumentReadyForDraw = null
        onBodyDrawn = null
        if (pool == null) {
            messageContentView.retireReaderDocument()
            messageContentView.destroy()
        } else {
            pool.release(messageContentView)
        }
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
