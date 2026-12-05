package app.smallthings.email.backend

internal object SmtpStatusBackend {
    init {
        MailNativeLibrary.load()
    }

    external fun parse(replyClass: Int, prefix: ByteArray): Int
}
