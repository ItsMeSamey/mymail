package app.smallthings.email.core.android.account

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.account.api.AccountManager

interface LegacyAccountManager : AccountManager<LegacyAccount>

fun LegacyAccountManager.requireAccount(accountId: AccountId): LegacyAccount =
    findById(accountId) ?: throw LegacyAccountNotFoundException(accountId)

class LegacyAccountNotFoundException(val accountId: AccountId) : IllegalStateException("Account not found: $accountId")
