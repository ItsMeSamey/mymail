package app.smallthings.email.compat.feature.account.common.domain.entity

data class AccountSyncOptions(
    val checkFrequencyInMinutes: Int = DEFAULT_CHECK_MINUTES,
    val showNotification: Boolean = true,
) {
    companion object { const val DEFAULT_CHECK_MINUTES = 15 }
}
