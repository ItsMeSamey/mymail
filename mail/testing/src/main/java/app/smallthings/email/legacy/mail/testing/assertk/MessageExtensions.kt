@file:Suppress("TooManyFunctions")

package app.smallthings.email.legacy.mail.testing.assertk

import assertk.Assert
import assertk.assertions.prop
import app.smallthings.email.legacy.mail.Body
import app.smallthings.email.legacy.mail.BodyPart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mail.internet.MimeValue
import app.smallthings.email.legacy.mail.internet.RawDataBody
import app.smallthings.email.legacy.mail.internet.TextBody

fun Assert<Part>.body() = prop(Part::getBody)

@JvmName("textBodyEncoding")
fun Assert<TextBody>.contentTransferEncoding() = prop(TextBody::getEncoding)

@JvmName("rawDataBodyEncoding")
fun Assert<RawDataBody>.contentTransferEncoding() = prop(RawDataBody::getEncoding)

fun Assert<Body>.asBytes() = transform { it.inputStream.readBytes() }

fun Assert<Body>.asText() = transform {
    String(MimeUtility.decodeBody(it).readBytes())
}

fun Assert<MimeMultipart>.bodyParts() = transform { it.bodyParts }

fun Assert<MimeMultipart>.bodyPart(index: Int): Assert<BodyPart> = transform { it.getBodyPart(index) }

fun Assert<Part>.mimeType() = transform { it.mimeType }

fun Assert<Part>.contentType() = transform { MimeParameterDecoder.decode(it.contentType) }

fun Assert<MimeValue>.value() = transform { it.value }

fun Assert<MimeValue>.parameter(name: String): Assert<String?> = transform { it.parameters[name] }
