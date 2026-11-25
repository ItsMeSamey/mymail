package app.smallthings.email.feature.mail.message.reader.api.ui.attachment

sealed interface AttachmentUiItem<out TPart> {
    val id: AttachmentUri
    val filename: String?
    val formattedSize: String
    val size: Long
    val mimeType: String?
    val part: TPart?
    val downloaded: Boolean
    val encrypted: Boolean
    val isUnavailable: Boolean get() = false

    data class RemoteImage<out TPart>(
        override val id: AttachmentUri,
        val url: String,
        override val filename: String?,
        override val formattedSize: String,
        override val size: Long,
        override val mimeType: String? = null,
        override val part: TPart? = null,
        override val downloaded: Boolean = false,
        override val encrypted: Boolean = false,
    ) : AttachmentUiItem<TPart>

    data class InlinedImage<out TPart>(
        override val id: AttachmentUri,
        val rawBase64: String,
        override val filename: String?,
        override val formattedSize: String,
        override val size: Long,
        override val mimeType: String? = null,
        override val part: TPart? = null,
        override val downloaded: Boolean = false,
        override val encrypted: Boolean = false,
    ) : AttachmentUiItem<TPart>

    data class File<out TPart>(
        override val id: AttachmentUri,
        override val filename: String?,
        override val formattedSize: String,
        override val size: Long,
        override val mimeType: String? = null,
        override val part: TPart? = null,
        override val downloaded: Boolean = false,
        override val encrypted: Boolean = false,
    ) : AttachmentUiItem<TPart>

    data class InlinedFile<out TPart>(
        override val id: AttachmentUri,
        override val filename: String?,
        override val formattedSize: String,
        override val size: Long,
        override val mimeType: String? = null,
        override val part: TPart? = null,
        override val downloaded: Boolean = false,
        override val encrypted: Boolean = false,
    ) : AttachmentUiItem<TPart>

    data class Unavailable<out TPart>(
        override val id: AttachmentUri,
        override val filename: String?,
        override val formattedSize: String,
        override val size: Long,
        override val mimeType: String?,
        override val part: TPart?,
        override val encrypted: Boolean,
    ) : AttachmentUiItem<TPart> {
        override val downloaded = false
        override val isUnavailable = true
    }
}

@JvmInline
value class AttachmentUri(val uri: String)
