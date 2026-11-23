package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.filter.FixedLengthInputStream
import app.smallthings.email.legacy.mail.internet.MimeHeader
import java.io.IOException

internal class FetchPartCallback(private val part: Part, private val bodyFactory: BodyFactory) :
    ImapResponseCallback {
    @Throws(IOException::class)
    override fun foundLiteral(response: ImapResponse, literal: FixedLengthInputStream): Any? {
        if (response.tag == null && ImapResponseParser.equalsIgnoreCase(response[1], "FETCH")) {
            // TODO: check for correct UID

            val contentTransferEncoding = part.getHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING)[0]
            val contentType = part.getHeader(MimeHeader.HEADER_CONTENT_TYPE)[0]

            return bodyFactory.createBody(contentTransferEncoding, contentType, literal)
        }
        return null
    }
}
