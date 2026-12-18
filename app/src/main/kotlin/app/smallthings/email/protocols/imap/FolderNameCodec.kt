package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.ImapFolderNameBackend
import java.nio.charset.MalformedInputException

internal object FolderNameCodec {
    fun encode(folderName: String, acceptUtf8Encoding: Boolean): String {
        if (acceptUtf8Encoding || folderName.isDirectAscii()) return folderName
        return checkNotNull(ImapFolderNameBackend.convert(folderName, encodeName = true))
    }

    @JvmStatic
    fun decode(encodedFolderName: String, acceptUtf8Encoding: Boolean): String {
        if (acceptUtf8Encoding || encodedFolderName.isDirectAscii()) return encodedFolderName
        return ImapFolderNameBackend.convert(encodedFolderName, encodeName = false) ?: throw MalformedInputException(1)
    }

    // A direct US-ASCII mailbox needs no byte or UTF-16 conversion in either direction.
    private fun String.isDirectAscii() = all { it in ' '..'~' && it != '&' }
}

/** Resolve either a stored relative ID or an already prefixed server ID without applying the wire codec. */
internal fun logicalImapMailboxName(serverId: String, combinedPrefix: String): String =
    if (serverId.equals(RealImapFolder.INBOX, ignoreCase = true) || serverId.startsWith(combinedPrefix)) serverId
    else combinedPrefix + serverId
