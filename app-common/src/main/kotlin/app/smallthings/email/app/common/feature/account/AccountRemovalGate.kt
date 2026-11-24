package app.smallthings.email.app.common.feature.account

fun interface AccountRemovalGate {
    fun remove(accountId: String, removeAccount: () -> Unit)
}
