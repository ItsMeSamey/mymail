package app.smallthings.email.feature.account.settings.impl.domain.usecase

import app.cash.turbine.test
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateAccountNameError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlin.test.Test
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome

internal class FakeAccountProfileRepository(
    initialAccountProfile: AccountProfile? = null,
) : AccountProfileRepository {

    private val accountProfileState = MutableStateFlow(initialAccountProfile)
    private val accountProfile: StateFlow<AccountProfile?> = accountProfileState

    override fun getAll(): Flow<List<AccountProfile>> {
        TODO("Not yet implemented")
    }

    override fun getById(id: AccountId): Flow<AccountProfile?> {
        return accountProfile
    }

    override suspend fun update(accountProfile: AccountProfile) {
        accountProfileState.update {
            accountProfile
        }
    }
}

internal class FakeMonogramCreator : AvatarMonogramCreator {
    override fun create(name: String?, email: String?): String {
        return name?.take(2)?.uppercase() ?: "XX"
    }
}

class GetAccountNameTest {

    @Test
    fun `should emit account name when account profile present`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val accountProfile = AccountProfile(
            id = accountId,
            name = "Test Account",
            color = 0xFF0000,
            avatar = Avatar.Icon(
                accountId = accountId,
                name = "star",
            ),
        )
        val testSubject = createTestSubject(accountProfile)

        // Act & Assert
        testSubject(accountId).test {
            val outcome = awaitItem()
            assertThat(outcome).isInstanceOf(Outcome.Success::class)

            val success = outcome as Outcome.Success
            assertThat(success.data).isEqualTo(accountProfile.name)
        }
    }

    @Test
    fun `should emit NotFound when account profile not present`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val testSubject = createTestSubject()

        // Act & Assert
        testSubject(accountId).test {
            val outcome = awaitItem()
            assertThat(outcome).isInstanceOf(Outcome.Failure::class)

            val failure = outcome as Outcome.Failure
            assertThat(failure.error).isInstanceOf(AccountSettingError.NotFound::class)
        }
    }

    private fun createTestSubject(
        accountProfile: AccountProfile? = null,
    ): UseCase.GetAccountName {
        return GetAccountName(
            repository = FakeAccountProfileRepository(accountProfile),
        )
    }
}

internal class GetAccountProfileTest {

    @Test
    fun `should emit profile when account profile present`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val accountProfile = AccountProfile(
            id = accountId,
            name = "Test Account",
            color = 0xFF0000,
            avatar = Avatar.Icon(
                accountId = accountId,
                name = "star",
            ),
        )
        val testSubject = createTestSubject(accountProfile)

        // Act & Assert
        testSubject(accountId).test {
            val outcome = awaitItem()
            assertThat(outcome).isInstanceOf(Outcome.Success::class)

            val success = outcome as Outcome.Success
            val profile = success.data

            assertThat(profile).isEqualTo(accountProfile)
        }
    }

    @Test
    fun `should emit NotFound when account profile not found`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val testSubject = createTestSubject()

        // Act & Assert
        testSubject(accountId).test {
            assertThat(awaitItem()).isEqualTo(
                Outcome.failure(
                    AccountSettingError.NotFound(
                        message = "AccountProfile not found for accountId: $accountId",
                    ),
                ),
            )
        }
    }

    private fun createTestSubject(
        accountProfile: AccountProfile? = null,
    ): UseCase.GetAccountProfile {
        return GetAccountProfile(
            repository = FakeAccountProfileRepository(accountProfile),
        )
    }
}

class ValidateAccountNameTest {

    private val testSubject = ValidateAccountName()

    @Test
    fun `should succeed when name is valid`() {
        // Act
        val result = testSubject("Valid Name")

        // Assert
        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when name is empty`() {
        // Act
        val result = testSubject("")

        // Assert
        assertThat(result).isInstanceOf<Outcome.Failure<ValidateAccountNameError>>()
            .prop(Outcome.Failure<ValidateAccountNameError>::error)
            .isInstanceOf<ValidateAccountNameError.EmptyName>()
    }

    @Test
    fun `should fail when name is blank`() {
        // Act
        val result = testSubject(" ")

        // Assert
        assertThat(result).isInstanceOf<Outcome.Failure<ValidateAccountNameError>>()
            .prop(Outcome.Failure<ValidateAccountNameError>::error)
            .isInstanceOf<ValidateAccountNameError.EmptyName>()
    }

    @Test
    fun `should fail when name is too long`() {
        // Arrange
        val longName = "a".repeat(255)

        // Act
        val result = testSubject(longName)

        // Assert
        assertThat(result).isInstanceOf<Outcome.Failure<ValidateAccountNameError>>()
            .prop(Outcome.Failure<ValidateAccountNameError>::error)
            .isInstanceOf<ValidateAccountNameError.TooLongName>()
    }
}

class ValidateAvatarMonogramTest {

    private val testSubject = ValidateAvatarMonogram()

    @Test
    fun `should succeed when monogram length is between 1 and 3`() {
        assertThat(testSubject("A")).isInstanceOf<Outcome.Success<Unit>>()
        assertThat(testSubject("AB")).isInstanceOf<Outcome.Success<Unit>>()
        assertThat(testSubject("ABC")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when monogram is a single multi-code-point emoji`() {
        // A ZWJ sequence (🐦‍🔥) spans several UTF-16 units but is a single grapheme cluster.
        assertThat(testSubject("🐦‍🔥")).isInstanceOf<Outcome.Success<Unit>>()
        assertThat(testSubject("👨‍👩‍👧‍👦")).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when monogram is empty`() {
        val result = testSubject("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateMonogramError.EmptyMonogram>()
    }

    @Test
    fun `should fail when monogram is blank`() {
        val result = testSubject(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateMonogramError.EmptyMonogram>()
    }

    @Test
    fun `should fail when monogram is longer than 3 characters`() {
        val result = testSubject("ABCD")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateMonogramError.TooLongMonogram>()
    }
}
