package app.smallthings.email.legacy.crypto.openpgp

import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.crypto.EncryptionResult
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.message.extractors.TextPartFinder

class OpenPgpEncryptionExtractor internal constructor(
    private val encryptionDetector: EncryptionDetector,
) : EncryptionExtractor {

    override fun extractEncryption(message: Message): EncryptionResult? {
        return if (encryptionDetector.isEncrypted(message)) {
            EncryptionResult(ENCRYPTION_TYPE, 0)
        } else {
            null
        }
    }

    companion object {
        const val ENCRYPTION_TYPE = "openpgp"

        @JvmStatic
        fun newInstance(): OpenPgpEncryptionExtractor {
            val textPartFinder = TextPartFinder()
            val encryptionDetector = EncryptionDetector(textPartFinder)
            return OpenPgpEncryptionExtractor(encryptionDetector)
        }
    }
}
