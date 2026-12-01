package app.smallthings.email.app.common.feature.account.usecase

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlin.test.Test
import app.smallthings.email.app.common.feature.mail.FakeData
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory

class DefaultGetDefaultAccountIdTest {

    @Test
    fun `return null when no accounts present`() {
        // Arrange
        val accountManager = FakeLegacyAccountManager(emptyList())
        val testSubject = DefaultGetDefaultAccountId(accountManager)

        // Act
        val result = testSubject()

        // Assert
        assertThat(result).isNull()
    }

    @Test
    fun `returns default account id`() {
        // Arrange
        val accountId = AccountIdFactory.create()
        val account = createLegacyAccount(accountId)
        val accountManager = FakeLegacyAccountManager(listOf(account))
        val testSubject = DefaultGetDefaultAccountId(accountManager)

        // Act
        val result = testSubject()

        // Assert
        assertThat(result).isEqualTo(accountId)
    }

    @Test
    fun `returns first account id when multiple accounts exist`() {
        // Arrange
        val firstAccountId = AccountIdFactory.create()
        val secondAccountId = AccountIdFactory.create()
        val firstAccount = createLegacyAccount(firstAccountId)
        val secondAccount = createLegacyAccount(secondAccountId)
        val accountManager = FakeLegacyAccountManager(listOf(firstAccount, secondAccount))
        val testSubject = DefaultGetDefaultAccountId(accountManager)

        // Act
        val result = testSubject()

        // Assert
        assertThat(result).isEqualTo(firstAccountId)
    }

    @Test
    fun `default skips an unfinished first account and is absent during onboarding`() {
        val pending = createLegacyAccount(AccountIdFactory.create()).copy(isFinishedSetup = false)
        val ready = createLegacyAccount(AccountIdFactory.create())
        assertThat(DefaultGetDefaultAccountId(FakeLegacyAccountManager(listOf(pending)))()).isNull()
        assertThat(DefaultGetDefaultAccountId(FakeLegacyAccountManager(listOf(pending, ready)))()).isEqualTo(ready.id)
    }

    private companion object {
        fun createLegacyAccount(id: AccountId): LegacyAccount {
            return FakeData.legacyAccount.copy(id = id, isFinishedSetup = true)
        }
    }
}
