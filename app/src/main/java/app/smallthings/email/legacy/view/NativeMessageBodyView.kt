package app.smallthings.email.legacy.view

import android.content.Context
import android.net.Uri
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import org.smallthingz.blitz.MessageBodyView

internal class NativeMessageBodyView(context: Context) : MessageBodyView(context) {
    private var imageResolver: ReaderImageResolver? = null

    var picturesBlocked: (() -> Unit)? = null
    override fun onRemotePicturesBlocked() { picturesBlocked?.invoke() }

    fun display(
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
        imageResolver?.retire()
        imageResolver = null
        picturesBlocked = null
        clearMessage()
    }
}
