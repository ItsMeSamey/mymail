package app.smallthings.email.backend

import app.smallthings.email.legacy.mail.AuthType

internal object SmtpStatusBackend {
    init {
        MailNativeLibrary.load()
    }

    private external fun repliesV1(): ByteArray
    private val replies = repliesV1().also { check(it.size == 601) }

    external fun responseV1(
        input: ByteArray, offset: Int, length: Int, mode: Int, state: IntArray,
    ): Int

    fun reply(code: Int) = SmtpReply(replies[code.coerceIn(0, replies.lastIndex)].toInt())

    external fun ehloV1(line: String): IntArray?
    external fun envelopeV1(address: String, sender: Boolean, utf8: Boolean, eightBit: Boolean): String?

    // Wire results from mail_backend::smtp::wire::AuthPlanV1.
    const val NO_AUTH = 0
    const val PLAIN = 1
    const val LOGIN = 2
    const val CRAM_MD5 = 3
    const val OAUTHBEARER = 4
    const val XOAUTH2 = 5
    const val EXTERNAL = 6
    const val MISSING_PLAIN = -1
    const val MISSING_CRAM_MD5 = -2
    const val MISSING_OAUTH = -3
    const val MISSING_EXTERNAL = -4
    const val NO_OAUTH_PROVIDER = -5

    private external fun authPlanV1(mode: Int, facts: Int): Int

    private val authMechanisms = arrayOf("PLAIN", "LOGIN", "CRAM-MD5", "OAUTHBEARER", "XOAUTH2", "EXTERNAL")

    fun authPlan(authType: AuthType, mechanisms: List<String>, hasOAuth: Boolean): Int {
        val mode = when (authType) {
            AuthType.NONE -> 0
            AuthType.PLAIN -> 1
            AuthType.CRAM_MD5 -> 2
            AuthType.XOAUTH2 -> 3
            AuthType.EXTERNAL -> 4
        }
        var facts = if (hasOAuth) 1 shl authMechanisms.size else 0
        authMechanisms.forEachIndexed { index, name ->
            if (name in mechanisms) facts = facts or (1 shl index)
        }
        return authPlanV1(mode, facts)
    }

    external fun bodyV2(frame: ByteArray, count: Int, cursor: Int, mode: Int): Long

    external fun receiptV1(report: Int, observed: Boolean, charged: Int, limit: Int): Int

    external fun journalReadV1(key: Int): String?
    external fun journalWriteV1(op: Int, limit: Int, db: java.util.function.ToLongBiFunction<String, String>): Boolean
}

// mail_backend::smtp::Reply::wire_v1
@JvmInline
internal value class SmtpReply(private val bits: Int) {
    val negative get() = bits and 1 != 0
    val permanent get() = bits and 2 != 0
    val readyForData get() = bits and 4 != 0
    val completed get() = bits and 8 != 0
}
