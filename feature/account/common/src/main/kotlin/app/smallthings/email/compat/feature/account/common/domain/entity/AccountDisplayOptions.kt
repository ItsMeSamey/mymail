package app.smallthings.email.compat.feature.account.common.domain.entity

data class AccountDisplayOptions(
    val accountName: String,
    val displayName: String,
    val emailSignature: String?,
)
