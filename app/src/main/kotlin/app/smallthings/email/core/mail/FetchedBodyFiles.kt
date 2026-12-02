package app.smallthings.email.legacy.mail

import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files

/** Release remaining temporary leaves of a fetched message, including leaves inside embedded messages. */
fun Message.fetchedBodyFiles(): Closeable = Closeable {
    val pending = ArrayDeque<Part>()
    pending.add(this)
    var failure: IOException? = null
    while (pending.isNotEmpty()) {
        when (val body = pending.removeLast().body) {
            is Message -> pending.add(body)
            is Multipart -> pending.addAll(body.bodyParts)
            is BinaryTempFileBody -> {
                val file = body.file ?: continue
                try {
                    Files.deleteIfExists(file.toPath())
                } catch (error: IOException) {
                    val previous = failure
                    if (previous == null) failure = error else previous.addSuppressed(error)
                }
            }
        }
    }
    failure?.let { throw it }
}
