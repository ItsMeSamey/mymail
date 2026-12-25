package app.smallthings.email.legacy.mailstore

import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.CertificateValidationException
import app.smallthings.email.legacy.mail.DefiniteSubmissionFailureException

/** An imported server ID belongs to this choice until the folder list resolves it or the user replaces it. */
data class SpecialFolderAssignment(
    val folderId: Long?,
    val selection: SpecialFolderSelection,
    val importedServerId: String? = null,
)

fun LegacyAccount.specialFolderAssignment(type: FolderType): SpecialFolderAssignment = when (type) {
    FolderType.ARCHIVE -> SpecialFolderAssignment(archiveFolderId, archiveFolderSelection, importedArchiveFolder)
    FolderType.DRAFTS -> SpecialFolderAssignment(draftsFolderId, draftsFolderSelection, importedDraftsFolder)
    FolderType.SENT -> SpecialFolderAssignment(sentFolderId, sentFolderSelection, importedSentFolder)
    FolderType.SPAM -> SpecialFolderAssignment(spamFolderId, spamFolderSelection, importedSpamFolder)
    FolderType.TRASH -> SpecialFolderAssignment(trashFolderId, trashFolderSelection, importedTrashFolder)
    else -> throw AssertionError("Unsupported: $type")
}

fun LegacyAccount.withSpecialFolderAssignment(type: FolderType, assignment: SpecialFolderAssignment): LegacyAccount =
    when (type) {
        FolderType.ARCHIVE -> copy(
            archiveFolderId = assignment.folderId,
            archiveFolderSelection = assignment.selection,
            importedArchiveFolder = assignment.importedServerId,
        )
        FolderType.DRAFTS -> copy(
            draftsFolderId = assignment.folderId,
            draftsFolderSelection = assignment.selection,
            importedDraftsFolder = assignment.importedServerId,
        )
        FolderType.SENT -> copy(
            sentFolderId = assignment.folderId,
            sentFolderSelection = assignment.selection,
            importedSentFolder = assignment.importedServerId,
        )
        FolderType.SPAM -> copy(
            spamFolderId = assignment.folderId,
            spamFolderSelection = assignment.selection,
            importedSpamFolder = assignment.importedServerId,
        )
        FolderType.TRASH -> copy(
            trashFolderId = assignment.folderId,
            trashFolderSelection = assignment.selection,
            importedTrashFolder = assignment.importedServerId,
        )
        else -> throw AssertionError("Unsupported: $type")
    }

data class OutboxSubmission(
    val attemptId: String,
    val disposition: Disposition,
    val discardRequested: Boolean,
) {
    enum class Disposition(val databaseName: String) {
        SUBMITTING("submitting"),
        ACCEPTED("accepted"),
        ;

        companion object {
            fun fromDatabaseName(value: String): Disposition = entries.first { it.databaseName == value }
        }
    }
}

enum class OutboxDeliveryStatus {
    PAUSED_FOR_DELETE,
    SENDING,
    UNCONFIRMED,
    ACCEPTED,
    ACCEPTED_DISCARD_PENDING,
}

class OutboxDeliveryException(val status: OutboxDeliveryStatus) : Exception(
    when (status) {
        OutboxDeliveryStatus.PAUSED_FOR_DELETE -> "Delivery is paused."
        OutboxDeliveryStatus.SENDING -> "The Outbox message is being processed. Try again when it finishes."
        OutboxDeliveryStatus.UNCONFIRMED -> "Delivery could not be confirmed."
        OutboxDeliveryStatus.ACCEPTED -> "Message sent. The copy could not be saved to Sent."
        OutboxDeliveryStatus.ACCEPTED_DISCARD_PENDING -> "Message sent. Outbox cleanup is pending."
    },
)

enum class OutboxFilingResult {
    SAVED_TO_SENT,
    CLEANED_UP,
    SAVE_FAILED,
    CLEANUP_FAILED,
    BUSY,
    UNAVAILABLE,
}

enum class OutboxDraftMoveResult {
    MOVED,
    BUSY,
    UNAVAILABLE,
    FAILED,
}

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

class SpecialLocalFoldersCreator(private val localStoreProvider: LocalStoreProvider) {
    /**
     * Prepares the real store before a new account is visible. A failed preference commit can leave a
     * prepared store behind, so a retry reuses the existing local roles without deleting or duplicating data.
     */
    fun prepareNewAccount(account: LegacyAccount): LegacyAccount =
        localStoreProvider.withUnpublishedStore(account.id) { store ->
            store.database.execute(true) { database ->
                val pop3 = account.incomingServerSettings.type == Protocols.POP3
                val ids = ThreadHeaderBackend.prepare(database, create = true, pop3 = pop3)
                if (!pop3) account else account.copy(
                    draftsFolderId = ids[1], draftsFolderSelection = SpecialFolderSelection.MANUAL,
                    sentFolderId = ids[2], sentFolderSelection = SpecialFolderSelection.MANUAL,
                    trashFolderId = ids[3], trashFolderSelection = SpecialFolderSelection.MANUAL,
                )
            }
        }
}
