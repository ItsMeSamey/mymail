package app.smallthings.email.feature.mail.message.list.internal.domain.usecase

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.domain.DomainContract
import app.smallthings.email.feature.mail.message.list.domain.model.SortCriteria
import app.smallthings.email.feature.mail.message.list.domain.model.SortType
import app.smallthings.email.feature.mail.message.list.extension.toSortType
import app.smallthings.email.core.android.account.SortType as LegacySortType

class GetSortCriteriaPerAccount(
    private val accountManager: LegacyAccountManager,
    private val getDefaultSortCriteria: DomainContract.UseCase.GetDefaultSortCriteria,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DomainContract.UseCase.GetSortCriteriaPerAccount {

    private val LegacyAccount.primarySortType: SortType
        get() = sortType.toSortType(isAscending = isSortAscending(sortType))

    private val LegacyAccount.secondarySortType: SortType?
        get() = isSortAscending(LegacySortType.SORT_DATE)
            .takeIf { primarySortType !in SortCriteria.SecondaryNotRequiredForSortTypes }
            ?.let(LegacySortType.SORT_DATE::toSortType)

    override suspend operator fun invoke(accountIds: Set<AccountId>): Map<AccountId?, SortCriteria> {
        val accounts = withContext(ioDispatcher) { accountManager.findAll() }
        val sortCriteria = buildMap {
            put(null, getDefaultSortCriteria())
            putAll(
                accounts.associate { account ->
                    account.id to SortCriteria(
                        primary = account.primarySortType,
                        secondary = account.secondarySortType,
                    )
                },
            )
        }
        return sortCriteria
    }
}
