package app.smallthings.email.legacy.mailstore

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
