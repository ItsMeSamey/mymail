package app.smallthings.email.legacy.backend.api

import app.smallthings.email.core.common.exception.MessagingException

/** A definite identity conflict requires review. A missing server response can still be retried. */
internal class PendingMailboxChanged : MessagingException(
    "A queued mail action could not be confirmed. " +
        "Review the queued action in Folder settings before repeating it.",
)
