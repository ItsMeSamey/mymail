package app.smallthings.email.core.file

import com.eygraber.uri.Uri

class AndroidMimeTypeResolver(
    private val getType: (Uri) -> String?,
) : MimeTypeResolver {

    override fun getMimeType(uri: Uri): MimeType? {
        return when (getType(uri)) {
            "image/jpeg" -> MimeType.JPEG
            "image/png" -> MimeType.PNG
            "application/pdf" -> MimeType.PDF
            else -> null
        }
    }
}
