package app.smallthings.email.feature.account.settings.impl.domain.usecase

import com.eygraber.uri.Uri
import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver

class FakeMimeTypeResolver(
    private val mimeTypeMap: Map<Uri, MimeType?> = emptyMap(),
) : MimeTypeResolver {
    override fun getMimeType(uri: Uri): MimeType? = mimeTypeMap[uri]
}
