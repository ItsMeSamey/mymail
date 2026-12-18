package app.smallthings.email.legacy.mailstore

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException

// Wire order in mail_backend::outbox::Receipt. No account, attempt ID, message or error text crosses JNI.
internal enum class Receipt {
    KeepClaim, MarkAccepted, RefundAuthentication, RefundCertificate, PermanentError, ReadAttempts, Ready, Exhausted,
}

internal class ProviderReceipt private constructor(val failure: Exception?) {
    private val report = when (failure) {
        null -> 1
        is AuthenticationFailedException -> 2
        is CertificateValidationException -> 3
        is DefiniteSubmissionFailureException -> if (failure.isPermanentFailure) 4 else 5
        else -> 0
    }

    private fun decision(): Receipt {
        val code = SmtpStatusBackend.receiptV1(report, false, 0, LegacyMail.MAX_SEND_ATTEMPTS)
        return Receipt.entries.getOrNull(code) ?: Receipt.KeepClaim
    }

    fun commit(store: OutboxStateRepository, messageId: Long, attemptId: String): Receipt {
        val receipt = decision()
        when (receipt) {
            Receipt.KeepClaim -> Unit
            Receipt.MarkAccepted -> {
                check(failure == null)
                store.markAccepted(messageId, attemptId)
            }
            Receipt.RefundAuthentication, Receipt.RefundCertificate, Receipt.PermanentError, Receipt.ReadAttempts -> {
                check(report == receipt.ordinal)
                store.finishRejectedSubmission(messageId, attemptId, receipt, checkNotNull(failure).message)
            }
            Receipt.Ready, Receipt.Exhausted -> error("Missing Outbox attempt count")
        }
        return receipt
    }

    companion object {
        // The transport is supplied only here. A receipt cannot call it again.
        @Suppress("TooGenericExceptionCaught")
        fun capture(transport: () -> Unit): ProviderReceipt {
            val failure = try {
                transport()
                null
            } catch (cancelled: java.util.concurrent.CancellationException) {
                // The durable SUBMITTING claim remains unconfirmed. Stop this pass.
                throw cancelled
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } catch (e: Exception) {
                e
            }
            return ProviderReceipt(failure)
        }
    }
}
