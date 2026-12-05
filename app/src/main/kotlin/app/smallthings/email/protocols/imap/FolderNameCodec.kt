package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.ImapFolderNameBackend
import java.nio.charset.MalformedInputException

internal class FolderNameCodec {
    var acceptUtf8Encoding = false

    fun encode(folderName: String): String {
        if (acceptUtf8Encoding || folderName.isDirectAscii()) return folderName
        return checkNotNull(ImapFolderNameBackend.convert(folderName, encodeName = true))
    }

    fun decode(encodedFolderName: String): String {
        if (acceptUtf8Encoding || encodedFolderName.isDirectAscii()) return encodedFolderName
        return ImapFolderNameBackend.convert(encodedFolderName, encodeName = false) ?: throw MalformedInputException(1)
    }

    // A direct US-ASCII mailbox needs no byte or UTF-16 conversion in either direction.
    private fun String.isDirectAscii() = all { it in ' '..'~' && it != '&' }
}
