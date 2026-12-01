package app.smallthings.email.legacy.activity

import assertk.assertThat
import assertk.assertions.isSameInstanceAs
import app.smallthings.email.legacy.UiFakeLegacyAccount
import kotlinx.coroutines.flow.Flow
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import org.junit.Test

class MessageHomeAccountSelectorTest {
    private val firstAccount = UiFakeLegacyAccount.create(AccountIdFactory.create())
    private val secondAccount = UiFakeLegacyAccount.create(AccountIdFactory.create())
    private val accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount))

    @Test
    fun `single-account search should replace current account`() {
        val search = LocalMessageSearch().apply {
            addAccountId(secondAccount.id)
        }

        val account = search.resolveAccount(
            currentAccount = firstAccount,
            accountManager = accountManager,
        )

        assertThat(account).isSameInstanceAs(secondAccount)
    }
}
