package app.smallthings.email.feature.account

interface AccountCapabilities {
    fun supportsUpload(accountId: AccountId): Boolean
}
