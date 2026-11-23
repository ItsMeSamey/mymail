package app.smallthings.email.legacy.mail.internet

import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import java.util.UUID

class MessageIdGenerator(private val uuidGenerator: UuidGenerator) {
    fun generateMessageId(message: Message): String {
        val uuid = uuidGenerator.randomUuid()
        val hostname = message.from.firstHostname ?: message.replyTo.firstHostname ?: "email.invalid"

        return "<$uuid@$hostname>"
    }

    private val Array<Address>?.firstHostname: String?
        get() = this?.firstOrNull()?.hostname

    companion object {
        @JvmStatic
        fun getInstance(): MessageIdGenerator = MessageIdGenerator(LegacyMailUuidGenerator())
    }
}

interface UuidGenerator {
    fun randomUuid(): String
}

class LegacyMailUuidGenerator : UuidGenerator {
    override fun randomUuid(): String {
        // We use upper case here to match Apple Mail Message-ID format (for privacy)
        return UUID.randomUUID().toString().uppercase()
    }
}
