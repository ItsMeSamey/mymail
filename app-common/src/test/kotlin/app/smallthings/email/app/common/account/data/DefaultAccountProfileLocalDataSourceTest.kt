package app.smallthings.email.app.common.account.data

import app.cash.turbine.test
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import kotlinx.coroutines.test.runTest
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_COLOR
import app.smallthings.email.account.fake.FakeAccountProfileData.PROFILE_NAME
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.storage.legacy.mapper.DefaultAccountProfileDataMapper
import app.smallthings.email.feature.account.storage.legacy.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.junit.Test

class DefaultAccountProfileLocalDataSourceTest {

    @Test
    fun `getAll should return all account profiles`() = runTest {
        // Arrange
        val accountId1 = AccountIdFactory.create()
        val legacyAccount1 = createLegacyAccount(accountId1)
        val accountProfile1 = createAccountProfile(accountId1)

        val accountId2 = AccountIdFactory.create()
        val legacyAccount2 = createLegacyAccount(accountId2)
        val accountProfile2 = createAccountProfile(accountId2)

        val testSubject = createTestSubject(listOf(legacyAccount1, legacyAccount2))

        // Act / Assert
        testSubject.getAll().test {
            val profiles = awaitItem()
            assertThat(profiles).isEqualTo(listOf(accountProfile1, accountProfile2))
        }
    }

    @Test
    fun `getAll should return empty list when no accounts found`() = runTest {
        // Arrange
        val testSubject = createTestSubject(emptyList())

        // Act / Assert
        testSubject.getAll().test {
            val result = awaitItem()
            assertThat(result).isEqualTo(emptyList())
        }
    }

    @Test
    fun `getById should return account profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val legacyAccount = createLegacyAccount(accountId)
        val accountProfile = createAccountProfile(accountId)
        val testSubject = createTestSubject(listOf(legacyAccount))

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(accountProfile)
        }
    }

    @Test
    fun `getById should return null when account is not found`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val testSubject = createTestSubject(emptyList())

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(null)
        }
    }

    @Test
    fun `update should save account profile`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val legacyAccount = createLegacyAccount(accountId)
        val accountProfile = createAccountProfile(accountId)

        val updatedName = "updatedName"
        val updatedAccountProfile = accountProfile.copy(name = updatedName)

        val testSubject = createTestSubject(listOf(legacyAccount))

        // Act / Assert
        testSubject.getById(accountId).test {
            assertThat(awaitItem()).isEqualTo(accountProfile)

            testSubject.update(updatedAccountProfile)

            assertThat(awaitItem()).isEqualTo(updatedAccountProfile)
        }
    }

    @Test
    fun `update cannot report success for a removed account`() = runTest {
        val testSubject = createTestSubject(emptyList())
        val removed = createAccountProfile(AccountIdFactory.create())

        assertFailure { testSubject.update(removed) }.isInstanceOf<IllegalStateException>()
    }

    private companion object Companion {
        fun createLegacyAccount(
            id: AccountId,
            displayName: String = PROFILE_NAME,
            color: Int = PROFILE_COLOR,
        ): LegacyAccount {
            return LegacyAccount(
                id = id,
                name = displayName,
                email = "demo@example.com",
                profile = ProfileDto(
                    id = id,
                    name = displayName,
                    color = color,
                    avatar = AvatarDto(
                        accountId = id,
                        avatarType = AvatarTypeDto.ICON,
                        avatarMonogram = null,
                        avatarImageUri = null,
                        avatarIconName = "star",
                    ),
                ),
                identities = listOf(
                    Identity(
                        signatureUse = false,
                        description = "Demo User",
                    ),
                ),
                incomingServerSettings = ServerSettings(
                    type = "imap",
                    host = "imap.example.com",
                    port = 993,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "test",
                    password = "password",
                    clientCertificateAlias = null,
                ),
                outgoingServerSettings = ServerSettings(
                    type = "smtp",
                    host = "smtp.example.com",
                    port = 465,
                    connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                    authenticationType = AuthType.PLAIN,
                    username = "test",
                    password = "password",
                    clientCertificateAlias = null,
                ),
            )
        }

        private fun createAccountProfile(
            accountId: AccountId,
            name: String = PROFILE_NAME,
            color: Int = PROFILE_COLOR,
        ): AccountProfile {
            return AccountProfile(
                id = accountId,
                name = name,
                color = color,
                avatar = Avatar.Icon(
                    accountId = accountId,
                    name = "star",
                ),
            )
        }

        private fun createTestSubject(
            accounts: List<LegacyAccount>,
        ): DefaultAccountProfileLocalDataSource {
            return DefaultAccountProfileLocalDataSource(
                accountManager = FakeLegacyAccountManager(
                    initialAccounts = accounts,
                ),
                dataMapper = DefaultAccountProfileDataMapper(
                    avatarMapper = DefaultAvatarDataMapper(),
                ),
            )
        }
    }
}
