package app.smallthings.email.compat.feature.settings.import

import app.smallthings.email.feature.account.AccountId

interface SettingsImportExternalContract {
    /**
     * Activate account after server password(s) have been provided on settings import.
     */
    interface AccountActivator {
        fun saveAccountPasswords(accountId: AccountId, incomingServerPassword: String?, outgoingServerPassword: String?)

        fun enableAccount(accountId: AccountId)
    }
}
