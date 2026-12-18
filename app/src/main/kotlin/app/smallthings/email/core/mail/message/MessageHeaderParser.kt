package app.smallthings.email.legacy.mail.message

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.Header

object MessageHeaderParser {
    /** The SQLite blob is an immutable snapshot for the entire synchronous call. */
    @Throws(MessagingException::class)
    @JvmStatic
    fun parse(header: ByteArray, collector: MessageHeaderCollector) {
        if (header.isEmpty()) return
        MailNativeLibrary.load()
        if (!visitStoredV2(header, collector, null)) throw MessagingException("Error parsing headers")
    }

    @Throws(MessagingException::class)
    fun lastThreadFields(header: ByteArray): Array<String?> {
        val fields = arrayOfNulls<String>(2)
        if (header.isNotEmpty()) {
            MailNativeLibrary.load()
            if (!visitStoredV2(header, null, fields)) throw MessagingException("Error parsing headers")
        }
        return fields
    }

    internal fun storedValues(header: ByteArray): List<Header> = ArrayList<Header>().also { result ->
        visitValues(header, { name, value -> result.add(Header(name, value)) }, null)
    }

    /** Date, From, Sender, Reply-To, To, Cc, Bcc. */
    internal fun storedDetails(header: ByteArray): Array<String?> = arrayOfNulls<String>(7).also {
        visitValues(header, null, it)
    }

    private fun visitValues(header: ByteArray, collector: MessageHeaderCollector?, details: Array<String?>?) {
        if (header.isEmpty()) return
        MailNativeLibrary.load()
        if (!visitStoredValuesV2(header, collector, details)) throw MessagingException("Error parsing headers")
    }

    private external fun visitStoredValuesV2(
        header: ByteArray,
        collector: MessageHeaderCollector?,
        details: Array<String?>?,
    ): Boolean

    @Suppress("unused") // Rust supplies the original span after the legacy first colon.
    private fun decodeStoredValue(header: ByteArray, start: Int, size: Int): String =
        decodeStored(header, start, size).trim()

    @Suppress("unused")
    private fun emitStoredValue(collector: MessageHeaderCollector, name: String, header: ByteArray, start: Int, size: Int) {
        collector.addRawHeader(name, decodeStoredValue(header, start, size))
    }

    private external fun visitStoredV2(
        header: ByteArray,
        collector: MessageHeaderCollector?,
        threadFields: Array<String?>?,
    ): Boolean

    @Suppress("unused") // Rust supplies an admitted slice of the original SQLite blob.
    private fun emitStored(collector: MessageHeaderCollector, name: String, header: ByteArray, start: Int, size: Int) {
        collector.addRawHeader(name, decodeStored(header, start, size))
    }

    @Suppress("unused") // Called directly for the fields of the two-slot threading projection.
    private fun decodeStored(header: ByteArray, start: Int, size: Int): String =
        String(header, start, size, Charsets.UTF_8)
}

fun interface MessageHeaderCollector {
    fun addRawHeader(name: String, raw: String)
}
