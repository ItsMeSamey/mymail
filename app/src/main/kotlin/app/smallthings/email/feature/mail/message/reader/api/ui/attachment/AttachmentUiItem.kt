package app.smallthings.email.feature.mail.message.reader.api.ui.attachment

/** One immutable platform binding. Kind follows attachment::model::CardSource. */
data class AttachmentUiItem<out TPart>(
    val id: AttachmentUri,
    val filename: String?,
    val formattedSize: String,
    val size: Long,
    val mimeType: String? = null,
    val part: TPart? = null,
    val downloaded: Boolean = false,
    val encrypted: Boolean = false,
    val kind: Kind = Kind.File,
) {
    enum class Kind { File, InlineFile, Image, InlineImage, Unavailable }
    val isUnavailable get() = kind == Kind.Unavailable
    val imageSource: String? get() = when (kind) {
        Kind.Image -> id.uri
        Kind.InlineImage -> if (id.uri.startsWith("data:", ignoreCase = true)) id.uri else "data:image/png;base64," + id.uri
        else -> null
    }
}

@JvmInline
value class AttachmentUri(val uri: String)
