@file:JvmName("PartExtensions")

package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.legacy.mail.Part

/**
 * Return the `charset` parameter value of this [Part]'s `Content-Type` header.
 */
val Part.charset: String?
    get() = contentType?.let(MimeParameterDecoder::basicCharset)

/** The MIME-declared name, without a generated fallback. Prefer Content-Disposition over Content-Type. */
internal fun Part.resolveAttachmentName(): String? = MimeParameterDecoder.attachmentName(this, display = false)
