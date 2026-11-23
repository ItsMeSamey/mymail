package app.smallthings.email.legacy.backends

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapClientInfo
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import org.junit.Test

class AccountImapStoreConfigTest {
    private val account = createAccount(AccountIdFactory.create())
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    private val testSubject = AccountImapStoreConfig(
        accountManager = accountManager,
        accountId = account.id,
        clientInfo = ImapClientInfo(appName = "App", appVersion = "1.0"),
    )

    @Test
    fun `should use settings changed after the config was created`() {
        // Arrange
        assertThat(testSubject.isSubscribedFoldersOnly()).isFalse()
        assertThat(testSubject.isExpungeImmediately()).isFalse()

        // Act
        accountManager.updateSync(account.id) {
            it.copy(isSubscribedFoldersOnly = true, expungePolicy = Expunge.EXPUNGE_IMMEDIATELY)
        }

        // Assert
        assertThat(testSubject.isSubscribedFoldersOnly()).isTrue()
        assertThat(testSubject.isExpungeImmediately()).isTrue()
    }

    @Test
    fun `should return false for a removed account`() {
        val testSubject = AccountImapStoreConfig(
            accountManager = FakeLegacyAccountManager(),
            accountId = account.id,
            clientInfo = ImapClientInfo(appName = "App", appVersion = "1.0"),
        )

        assertThat(testSubject.isSubscribedFoldersOnly()).isFalse()
        assertThat(testSubject.isExpungeImmediately()).isFalse()
    }

    @Test
    fun `client identity reads changes after backend creation`() {
        var presetKey = "mobile"
        val config = AccountImapStoreConfig(
            accountManager = accountManager,
            accountId = account.id,
            clientInfo = ImapClientInfo(appName = "App", appVersion = "1.0"),
            clientIdPresetKey = { presetKey },
        )
        assertThat(config.defaultClientIdPresetKey()).isEqualTo("mobile")
        presetKey = "desktop"
        assertThat(config.defaultClientIdPresetKey()).isEqualTo("desktop")
    }

    private fun createAccount(accountId: AccountId): LegacyAccount {
        val serverSettings = ServerSettings(
            type = "imap",
            host = "imap.example.org",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = accountId,
            name = "Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Account",
                color = -1,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "AC",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            incomingServerSettings = serverSettings,
            outgoingServerSettings = serverSettings.copy(type = "smtp", port = 587),
            identities = listOf(Identity(email = "user@example.com")),
            isSubscribedFoldersOnly = false,
            expungePolicy = Expunge.EXPUNGE_MANUALLY,
        )
    }
}
