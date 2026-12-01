package app.smallthings.email.legacy.mail.store.imap

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal fun setUpImapCompression(
    socketInput: InputStream,
    socketOutput: OutputStream,
    install: (InputStream, OutputStream) -> Unit,
) {
    val inflater = Inflater(true)
    var deflater: Deflater? = null
    var installed = false
    try {
        deflater = Deflater(Deflater.BEST_SPEED, true)
        val input = object : InflaterInputStream(socketInput, inflater) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    inf.end()
                }
            }
        }
        // RFC 4978 requires one raw stream whose peer can read a command at each flush.
        val output = object : DeflaterOutputStream(socketOutput, deflater, true) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    def.end()
                }
            }
        }
        install(input, output)
        installed = true
    } finally {
        if (!installed) {
            inflater.end()
            deflater?.end()
        }
    }
}
