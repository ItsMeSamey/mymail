package app.smallthings.email.legacy.ui.messageview

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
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
import android.view.ViewGroup
import android.webkit.WebView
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.smallthings.email.legacy.helper.ClipboardManager
import app.smallthings.email.legacy.helper.Utility
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.android.contact.ContactIntentHelper
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.AttachmentCard
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named

@SuppressLint("RestrictedApi") // AppCompat supplies only the menu model. NativeMailMenu owns the window.
class MessageContainerView(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs),
    KoinComponent {

    private val displayHtml: DisplayHtml by inject(named("MessageView"))
    private val webViewConfigProvider: WebViewConfigProvider by inject()
    private val clipboardManager: ClipboardManager by inject()
    private val linkTextHandler: LinkTextHandler by inject()

    private lateinit var layoutInflater: LayoutInflater

    private lateinit var messageContentView: MessageWebView
    private lateinit var attachmentsContainer: ViewGroup
    private lateinit var unsignedTextContainer: View
    private lateinit var unsignedTextDivider: View
    private lateinit var unsignedText: NativeXmlTextView

    private var released = false
    private var currentHtmlText: String? = null
    private var attachmentReaderViewModel: MessageReaderViewContract.ViewModel<Part>? = null
    private var attachmentOwnerLifecycle: Lifecycle? = null
    private val attachments = mutableMapOf<Uri, AttachmentViewInfo>()
    private val readerAttachments = mutableListOf<AttachmentViewInfo>()
    private var attachmentCallback: AttachmentViewCallback? = null
    private var currentAttachmentResolver: AttachmentResolver? = null
    private var contextActions: NativeMailMenu? = null

    @get:JvmName("hasHiddenExternalImages")
    var hasHiddenExternalImages = false
        private set

    public override fun onFinishInflate() {
        super.onFinishInflate()

        layoutInflater = LayoutInflater.from(context)

        messageContentView = findViewById<MessageWebView>(R.id.message_content).apply {
            if (!isInEditMode) {
                configure(webViewConfigProvider.createForMessageView())
            }

            setOnLongClickListener { showContextActions(this) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                setOnContextClickListener { showContextActions(this) }
            }
            visibility = VISIBLE
        }

        attachmentsContainer = findViewById(R.id.attachments_container)
        unsignedTextContainer = findViewById(R.id.message_unsigned_container)
        unsignedTextDivider = findViewById(R.id.message_unsigned_divider)
        unsignedText = findViewById(R.id.message_unsigned_text)
    }

    private fun showContextActions(webView: WebView): Boolean {
        if (released || !webView.isShown || !webView.hasWindowFocus()) return false
        val menu = contentActionsFor(webView) ?: return false
        contextActions?.close()
        contextActions = NativeMailMenu(webView, menu).also { it.show() }
        return contextActions?.isShowing == true
    }

    internal fun contentActionsFor(webView: WebView): Menu? {
        val hitTestResult = webView.hitTestResult ?: return null
        val menu = ContentActionMenu(context)

        when (hitTestResult.type) {
            HitTestResult.SRC_ANCHOR_TYPE -> {
                createLinkMenu(menu, webView, linkUrl = hitTestResult.extra)
            }

            HitTestResult.IMAGE_TYPE -> {
                createImageMenu(menu, imageUrl = hitTestResult.extra)
            }

            HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                createImageLinkMenu(menu, webView, imageUrl = hitTestResult.extra)
            }

            HitTestResult.PHONE_TYPE -> {
                createPhoneNumberMenu(menu, phoneNumber = hitTestResult.extra)
            }

            HitTestResult.EMAIL_TYPE -> {
                createEmailMenu(menu, email = hitTestResult.extra)
            }
        }
        return menu.takeIf { it.size() > 0 }
    }

    private fun createLinkMenu(
        menu: ContentActionMenu,
        webView: WebView,
        linkUrl: String?,
        showCopyLinkTextItem: Boolean = true,
    ) {
        if (linkUrl == null) return

        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released) return@OnMenuItemClickListener false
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
                    val message = linkTextHandler.obtainMessage()
                    webView.requestFocusNodeHref(message)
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

        if (showCopyLinkTextItem) {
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

        val imageUri = Uri.parse(imageUrl)
        val attachmentViewInfo = getAttachmentViewInfoIfCidUri(imageUri)
        val inlineImage = attachmentViewInfo != null

        val listener = MenuItem.OnMenuItemClickListener { item ->
            if (released) return@OnMenuItemClickListener false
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
            menu.setHeading(imageUrl)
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

    private fun createImageLinkMenu(menu: ContentActionMenu, webView: WebView, imageUrl: String?) {
        val linkUrl = webView.getLinkUrl()

        createImageMenu(menu, imageUrl)
        createLinkMenu(menu, webView, linkUrl, showCopyLinkTextItem = false)
    }

    private fun createPhoneNumberMenu(menu: ContentActionMenu, phoneNumber: String?) {
        if (phoneNumber == null) return

        val listener = MenuItem.OnMenuItemClickListener { item ->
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

        val listener = MenuItem.OnMenuItemClickListener { item ->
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

    private fun getAttachmentViewInfoIfCidUri(uri: Uri): AttachmentViewInfo? {
        if (uri.scheme != "cid") return null

        val attachmentResolver = checkNotNull(currentAttachmentResolver)

        val cid = uri.schemeSpecificPart
        val internalUri = attachmentResolver.getAttachmentUriForContentId(cid)

        return attachments[internalUri]
    }

    private fun startActivityIfAvailable(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.error_activity_not_found, Toast.LENGTH_LONG).show()
        }
    }

    private fun setLoadPictures(enable: Boolean) {
        messageContentView.blockNetworkData(!enable)
    }

    fun showPictures() {
        setLoadPictures(true)
        refreshDisplayedContent()
    }

    internal fun displayMessageViewContainer(
        messageViewInfo: MessageViewInfo,
        renderPlainFormat: Boolean,
        allowRemotePictures: () -> Boolean,
        hideUnsignedTextDivider: Boolean,
        attachmentCallback: AttachmentViewCallback?,
        messageReaderViewModel: MessageReaderViewContract.ViewModel<Part>,
    ) {
        // Each document owns its WebView, resolver and decision about remote images.
        check(!released && currentHtmlText == null)
        this.attachmentCallback = attachmentCallback

        val messageText = if (!renderPlainFormat) {
            messageViewInfo.text
        } else {
            displayHtml.wrapMessageContent(messageViewInfo.textPlainFormatted)
        }

        // Register attachments so inline images (CIDs) can be resolved
        messageViewInfo.attachments?.forEach {
            attachments[it.internalUri] = it
            readerAttachments += it
        }
        messageViewInfo.extraAttachments?.forEach {
            attachments[it.internalUri] = it
            readerAttachments += it
        }

        if (!renderPlainFormat && messageText != null && Utility.hasExternalImages(messageText)) {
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
        refreshDisplayedContent()
        renderAttachments(messageReaderViewModel, messageViewInfo)

        if (!messageViewInfo.extraText.isNullOrEmpty()) {
            unsignedTextContainer.isVisible = true
            unsignedTextDivider.isGone = hideUnsignedTextDivider
            unsignedText.text = messageViewInfo.extraText
        }
    }

    private fun refreshDisplayedContent() {
        val htmlText = checkNotNull(currentHtmlText)

        messageContentView.displayHtmlContentWithInlineAttachments(
            htmlText = htmlText,
            attachmentResolver = currentAttachmentResolver,
            onPageFinishedListener = null,
        )
    }

    private fun renderAttachments(
        viewModel: MessageReaderViewContract.ViewModel<Part>,
        messageViewInfo: MessageViewInfo,
    ) {
        attachmentReaderViewModel = viewModel
        viewModel.event(
            MessageReaderViewContract.Event.UpdateAttachments(
                nonInlineAttachments = messageViewInfo.attachments,
                extraNonInlineAttachments = messageViewInfo.extraAttachments,
            ),
        )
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
                            // Resolve originals before changing views; duplicate URIs may have distinct Parts.
                            val bindings = items.mapNotNull { attachment ->
                                readerAttachments.firstOrNull {
                                    it.uri == attachment.id.uri && it.part === attachment.part
                                }?.let { attachment to it }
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
                                        if (readerAttachments.any { it === info }) callback?.onViewAttachment(info)
                                    },
                                    onDownloadClick = {
                                        if (readerAttachments.any { it === info }) {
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
        clearMessageBindings()
        attachmentCallback = null
        messageContentView.setOnLongClickListener(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) messageContentView.setOnContextClickListener(null)
        removeView(messageContentView)
        messageContentView.stopLoading()
        messageContentView.destroy()
    }

    private fun clearMessageBindings() {
        contextActions?.close()
        contextActions = null
        attachmentReaderViewModel = null
        attachmentOwnerLifecycle = null
        attachments.clear()
        readerAttachments.clear()
        retireAttachmentChildren(attachmentsContainer)
        attachmentsContainer.removeAllViews()

        currentHtmlText = null
        currentAttachmentResolver = null
    }

    fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
        // A late download must not update a later render, even if its URI or nullable Part matches.
        if (readerAttachments.none { it === attachment } || !attachment.isContentAvailable) return
        val lifecycle = attachmentOwnerLifecycle ?: findViewTreeLifecycleOwner()?.lifecycle
        if (lifecycle?.currentState == Lifecycle.State.DESTROYED) return
        attachmentReaderViewModel?.event(MessageReaderViewContract.Event.RefreshAttachment(attachment))
    }

    private fun WebView.getLinkUrl(): String? {
        val looper = requireNotNull(Looper.myLooper())
        val handler = Handler(looper)
        val message = handler.obtainMessage()
        requestFocusNodeHref(message)

        return message.data.getString("url")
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
