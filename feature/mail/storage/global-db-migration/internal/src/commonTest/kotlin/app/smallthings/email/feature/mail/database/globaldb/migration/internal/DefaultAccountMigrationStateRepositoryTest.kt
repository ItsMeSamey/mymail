package app.smallthings.email.feature.mail.database.globaldb.migration.internal

import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.storage.globaldb.migration.AccountMigrationState
import app.smallthings.email.feature.mail.storage.globaldb.migration.AppMigrationState
import app.smallthings.email.feature.mail.storage.globaldb.migration.internal.DefaultAccountMigrationStateRepository

internal class DefaultAccountMigrationStateRepositoryTest {

    private val fakeRepository = FakeAppMigrationStateRepository()

    private val testSubject = DefaultAccountMigrationStateRepository(
        appMigrationStateRepository = fakeRepository,
    )

    @BeforeTest
    fun setup() = runTest {
        fakeRepository.update(AppMigrationState.NotStarted)
    }

    @Test
    fun `should return NotStarted when app migration is not started`() = runTest {
        val accountId = AccountIdFactory.create()

        val result = testSubject.getByAccountId(accountId)

        assertThat(result).isEqualTo(AccountMigrationState.NotStarted)
    }

    @Test
    fun `should return Completed when app migration is completed`() = runTest {
        val accountId = AccountIdFactory.create()
        fakeRepository.update(AppMigrationState.Completed)

        val result = testSubject.getByAccountId(accountId)

        assertThat(result).isEqualTo(AccountMigrationState.Completed)
    }
}
