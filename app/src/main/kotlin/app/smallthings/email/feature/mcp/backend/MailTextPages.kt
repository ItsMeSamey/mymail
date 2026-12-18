package app.smallthings.email.feature.mcp.backend

import app.smallthings.email.backend.MailNativeLibrary

/** Offsets and limits count Unicode code points, never UTF-16 code units or UTF-8 bytes. */
internal object MailTextPages {
    data class Page(val text: String, val nextOffset: Int?)

    init { MailNativeLibrary.load() }

    @JvmStatic private external fun inspectV1(text: String, operation: Int, offset: Int, limit: Int): Long
    @JvmStatic private external fun searchPlanV1(): Array<String>
    @JvmStatic private external fun scalarV1(text: String, kind: Int): Long
    @JvmStatic private external fun decodeAttachmentV1(text: String): ByteArray?
    @JvmStatic private external fun encodeAttachmentV1(bytes: ByteArray): ByteArray

    enum class Wire { Hex64, Operation, Revision, Decimal, ContentType }
    fun wireNumber(text: String, kind: Wire): Long = scalarV1(text, kind.ordinal)
    fun fits(text: String, bytes: Int): Boolean = text.length <= bytes && inspectV1(text, 2, 0, 0) in 0L..bytes.toLong()
    fun decodeAttachment(text: String): ByteArray? = decodeAttachmentV1(text)
    fun encodeAttachment(bytes: ByteArray): ByteArray = encodeAttachmentV1(bytes)

    fun strictUtf8Size(text: String): Long = checked(inspectV1(text, 2, 0, 0))

    fun searchPlan(): Array<String> = searchPlanV1().also { check(it.size == 22) }


    fun page(text: String, offset: Int, limit: Int): Page {
        val receipt = checked(inspectV1(text, 1, offset, limit))
        val start = (receipt ushr 31).toInt() and Int.MAX_VALUE
        val end = receipt.toInt() and Int.MAX_VALUE
        return Page(text.substring(start, end), if ((receipt ushr 62) != 0L) offset + limit else null)
    }

    /** The complete page failed its wire budget; only a strict, advancing prefix is legal. */
    fun jsonPrefix(text: String, offset: Int, room: Int): Page {
        val receipt = checked(inspectV1(text, 3, offset, room))
        if (receipt == 0L) throw MailBackendException("result_too_large")
        val end = receipt.toInt()
        val next = (receipt ushr 32).toInt()
        check(end in 1 until text.length && next > offset)
        return Page(text.substring(0, end), next)
    }

    fun requireUnicode(text: String) {
        checked(inspectV1(text, 0, 0, 0))
    }

    fun utf8Size(text: String): Long {
        val size = inspectV1(text, 2, 0, 0)
        // This is a MIME size check, not the strict paging/authoring Unicode gate.
        return if (size == -1L) text.toByteArray(Charsets.UTF_8).size.toLong() else checked(size)
    }

    private fun checked(receipt: Long): Long {
        when (receipt) {
            -1L -> throw MailBackendException("invalid_unicode")
            -2L -> throw MailBackendException("invalid_page")
            -3L -> throw MailBackendException("invalid_offset")
        }
        check(receipt >= 0) { "Invalid native MIME text receipt" }
        return receipt
    }
}
