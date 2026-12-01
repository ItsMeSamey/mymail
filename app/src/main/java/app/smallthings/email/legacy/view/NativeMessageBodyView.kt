package app.smallthings.email.legacy.view

import android.content.Context
import android.net.Uri
import android.view.MotionEvent
import androidx.core.view.OneShotPreDrawListener
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import org.smallthingz.blitz.MessageBodyView

class NativeMessageBodyView @JvmOverloads constructor(context: Context, attrs: android.util.AttributeSet? = null) : MessageBodyView(context, attrs) {
    private var imageResolver: ReaderImageResolver? = null

    var picturesBlocked: (() -> Unit)? = null
    override fun onRemotePicturesBlocked() { picturesBlocked?.invoke() }

    private var previewTicket = 0L
    internal var hasPreview = false
        private set
    internal var committedPreview: Long? = null
        private set

    fun configure(config: WebViewConfig) {
        setAutoFitWidth(config.autoFitWidth)
        configure(config.useDarkMode, config.textZoom)
    }

    fun displayPreview(html: String, ready: () -> Unit) {
        retire()
        val ticket = previewTicket
        hasPreview = true
        setOnTouchListener { _, _ -> true }
        displayHtmlContent(html, true, null, null) { error ->
            if (ticket == previewTicket && error == null) {
                committedPreview = ticket
                ready()
            }
        }
    }

    fun afterPreviewLayout(action: () -> Unit) {
        val ticket = previewTicket
        OneShotPreDrawListener.add(this) { if (ticket == previewTicket && hasPreview) action() }
        invalidate()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        hasPreview || super.onInterceptTouchEvent(event)

    fun displayQuote(html: String, attachments: AttachmentResolver?) =
        display(html, attachments, { null }, false) {}

    fun displaySignature(html: String) = display(html, null, { null }, true) {}

    internal fun display(
        html: String,
        attachments: AttachmentResolver?,
        cacheKey: () -> String?,
        allowRemoteImages: Boolean,
        onComplete: RenderListener,
    ) {
        imageResolver?.retire()
        val resolver = ReaderImageResolver(context, cacheKey).also { it.activate() }
        imageResolver = resolver
        displayHtmlContent(
            html, !allowRemoteImages,
            { source ->
                Uri.parse(source).schemeSpecificPart?.let { attachments?.getAttachmentUriForContentId(it) }
                    ?.let { context.contentResolver.openInputStream(it) }
            },
            resolver::openNativePicture,
            onComplete,
        )
    }

    fun retire() {
        previewTicket++
        hasPreview = false
        committedPreview = null
        setOnTouchListener(null)
        imageResolver?.retire()
        imageResolver = null
        picturesBlocked = null
        clearMessage()
    }
}
