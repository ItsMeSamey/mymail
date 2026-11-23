package app.smallthings.email.compat.feature.account.edit.domain

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.feature.account.AccountId

interface AccountEditDomainContract {

    interface UseCase {

        fun interface LoadAccountState {
            suspend fun execute(accountId: AccountId): AccountState
        }

        fun interface GetAccountState {
            suspend fun execute(accountId: AccountId): AccountState
        }

        fun interface SaveServerSettings {
            suspend fun execute(accountId: AccountId, isIncoming: Boolean)
        }
    }
}
