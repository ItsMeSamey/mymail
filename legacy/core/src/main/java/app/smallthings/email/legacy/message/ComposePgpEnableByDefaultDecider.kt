package app.smallthings.email.legacy.message

import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector
import app.smallthings.email.legacy.mail.Message

class ComposePgpEnableByDefaultDecider {
    fun shouldEncryptByDefault(localMessage: Message?) = messageIsEncrypted(localMessage)

    private fun messageIsEncrypted(localMessage: Message?) =
        localMessage?.let {
            MessageCryptoStructureDetector.findMultipartEncryptedParts(it).isNotEmpty()
        } ?: false
}
