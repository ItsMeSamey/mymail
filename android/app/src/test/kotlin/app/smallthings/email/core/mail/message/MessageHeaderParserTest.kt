package app.smallthings.email.legacy.mail.message

import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.internet.MimeUtility
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageHeaderParserTest {
    @Test
    fun `short UTF-8 and fallback records keep platform decoding and exact folds`() {
        val records = listOf(
            "X(comment:part): \u0000\uFEFF\uD83C\uDF10\r\n\tź".toByteArray(),
            "X:".toByteArray() + byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte()),
            "X:".toByteArray() + byteArrayOf(0xf0.toByte(), 0x90.toByte()),
            ("X:" + "a".repeat(1022)).toByteArray(),
            ("X:" + "b".repeat(1023)).toByteArray(),
            "X: final".toByteArray(),
        )
        val input = records.fold(ByteArray(0)) { block, record -> block + record + "\r\n".toByteArray() }
        val actual = mutableListOf<Pair<String, String>>()
        MessageHeaderParser.parse(input) { name, raw -> actual.add(name to raw) }
        assertThat(actual.toList()).isEqualTo(records.map { "X" to String(it, Charsets.UTF_8) })
    }

    @Test
    fun `parse should preserve UTF-8 attachment filename`() {
        // Arrange
        val expectedFilename = "Wspaniały świat.mp3"
        val headerData = "Content-Disposition: attachment; filename=\"$expectedFilename\"\r\n\r\n"
        val header = MimeHeader()

        // Act
        MessageHeaderParser.parse(headerData.toByteArray(Charsets.UTF_8)) { name, raw ->
            header.addRawHeader(name, raw)
        }
        val contentDisposition = header.getFirstHeader(MimeHeader.HEADER_CONTENT_DISPOSITION)
        val filename = MimeUtility.getHeaderParameter(contentDisposition, "filename")

        // Assert
        assertThat(filename).isEqualTo(expectedFilename)
    }

    @Test
    fun lastLocalThreadingFields() {
        val input = "References: <first>\r\nIn-Reply-To: <reply>\nReFeReNcEs(comment:x): <last>\n\t<fold>\n\nReferences: <body>"
        val fields = MessageHeaderParser.lastThreadFields(input.toByteArray(Charsets.UTF_8))
        assertThat(fields.toList()).isEqualTo(listOf("In-Reply-To: <reply>", "ReFeReNcEs(comment:x): <last>\n\t<fold>"))
    }

    @Test
    fun storedMetadataOnlyDecodesTheFirstDetailOccurrence() {
        val first = "From (x:y): \u2003\u2003\r\nFROM: \u2003two\u2003\r\nX-Other: skip\r\n: empty\r\nBcc:\r\n".toByteArray()
        assertEquals(
            listOf(null, "y):", null, null, null, null, ""),
            MessageHeaderParser.storedDetails(first).toList(),
        )
        assertEquals(
            listOf(Header("From", "y):"), Header("FROM", "two"), Header("X-Other", "skip"), Header("", "empty"), Header("Bcc", "")),
            MessageHeaderParser.storedValues(first),
        )
        val malformed = "From: ".toByteArray() + byteArrayOf(0xc3.toByte(), 0x20) + "\r\nBcc:\r\n".toByteArray()
        assertEquals(
            listOf(null, "\uFFFD", null, null, null, null, ""),
            MessageHeaderParser.storedDetails(malformed).toList(),
        )
    }

}
