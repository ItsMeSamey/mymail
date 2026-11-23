package app.smallthings.email.compat.feature.account.common

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.feature.account.AccountId

interface AccountCommonExternalContract {

    fun interface AccountStateLoader {
        suspend fun loadAccountState(accountId: AccountId): AccountState?
    }
}
