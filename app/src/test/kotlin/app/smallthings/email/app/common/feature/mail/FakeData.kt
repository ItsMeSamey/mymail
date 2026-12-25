package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.account.fake.FakeAccountData
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.backend.imap.ImapRemoteFolderCreatorFactory
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import assertk.assertThat
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isSameInstanceAs
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome

object FakeData {
    val legacyAccount = LegacyAccount(
        id = FakeAccountData.ACCOUNT_ID,
        name = "user@example.com",
        profile = ProfileDto(
            id = FakeAccountData.ACCOUNT_ID,
            name = "user@example.com",
            color = 0,
            avatar = AvatarDto(
                accountId = FakeAccountData.ACCOUNT_ID,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "us",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        ),
        identities = listOf(Identity(email = "user@example.com")),
        email = "user@example.com",
        deletePolicy = DeletePolicy.NEVER,
        incomingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
        outgoingServerSettings = ServerSettings(
            type = Protocols.IMAP,
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "pass",
            clientCertificateAlias = null,
        ),
    )
}

class FakeImapRemoteFolderCreatorFactory : ImapRemoteFolderCreatorFactory {

    var lastAccountId: AccountId? = null

    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        lastAccountId = accountId

        return object : RemoteFolderCreator {
            override suspend fun create(
                folderServerId: app.smallthings.email.feature.mail.folder.api.FolderServerId,
                mustCreate: Boolean,
                folderType: app.smallthings.email.feature.mail.folder.FolderType,
            ) = Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
        }
    }
}

class RemoteFolderCreatorResolverTest {

    private val accountManager = FakeLegacyAccountManager()

    private val imapFactory = FakeImapRemoteFolderCreatorFactory()

    private val router = RemoteFolderCreatorResolver(
        accountManager = accountManager,
        imapFactory = imapFactory,
    )

    @Test
    fun `when account is IMAP then delegate to imapFactory`() = runTest {
        // Arrange
        val account = FakeData.legacyAccount.copy(
            incomingServerSettings = FakeData.legacyAccount.incomingServerSettings.copy(type = Protocols.IMAP),
        )
        accountManager.create(account)

        // Act
        val result = router.create(account.id)

        // Assert
        assertThat(result).isNotSameInstanceAs(NoOpRemoteFolderCreator)
    }

    @Test
    fun `when account is POP3 then return NoOp`() = runTest {
        // Arrange
        val account = FakeData.legacyAccount.copy(
            incomingServerSettings = FakeData.legacyAccount.incomingServerSettings.copy(type = Protocols.POP3),
        )
        accountManager.create(account)

        // Act
        val result = router.create(account.id)

        // Assert
        assertThat(result).isSameInstanceAs(NoOpRemoteFolderCreator)
    }
}
