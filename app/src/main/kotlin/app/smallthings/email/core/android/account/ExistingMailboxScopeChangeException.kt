package app.smallthings.email.core.android.account

/** Cached folders and pending commands still belong to this account's existing incoming mailbox. */
class ExistingMailboxScopeChangeException : IllegalStateException("Incoming mailbox requires a separate account")
