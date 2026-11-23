package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.common.domain.entity.Account
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.MailConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import kotlinx.coroutines.test.runTest
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Test

class CreateAccountTest {

    @Test
    fun `should successfully create account`() = runTest {
        val accountId = AccountIdFactory.create()
        var recordedAccount: Account? = null
        val createAccount = CreateAccount(
            accountCreator = { account ->
                recordedAccount = account
                AccountCreatorResult.Success(accountId = accountId)
            },
            uuidGenerator = { accountId },
        )

        val result = createAccount.execute(
            AccountState(
                emailAddress = EMAIL_ADDRESS,
                incomingServerSettings = INCOMING_SETTINGS,
                outgoingServerSettings = OUTGOING_SETTINGS,
                authorizationState = AUTHORIZATION_STATE,
                specialFolderSettings = SPECIAL_FOLDER_SETTINGS,
                displayOptions = DISPLAY_OPTIONS,
                syncOptions = SYNC_OPTIONS,
            ),
        )

        assertThat(result).isEqualTo(AccountCreatorResult.Success(accountId))
        assertThat(recordedAccount).isEqualTo(
            Account(
                id = accountId,
                emailAddress = EMAIL_ADDRESS,
                incomingServerSettings = INCOMING_SETTINGS,
                outgoingServerSettings = OUTGOING_SETTINGS,
                authorizationState = AUTHORIZATION_STATE.value,
                specialFolderSettings = SPECIAL_FOLDER_SETTINGS,
                options = OPTIONS,
            ),
        )
    }

    private companion object {
        const val EMAIL_ADDRESS = "user@example.com"

        val INCOMING_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.com",
            port = 993,
            connectionSecurity = MailConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val OUTGOING_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = MailConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val AUTHORIZATION_STATE = AuthorizationState("authorization state")

        val SPECIAL_FOLDER_SETTINGS = SpecialFolderSettings(
            archiveSpecialFolderOption = SpecialFolderOption.Special(
                remoteFolder = RemoteFolder(FolderServerId("archive"), "archive", FolderType.ARCHIVE),
            ),
            draftsSpecialFolderOption = SpecialFolderOption.Special(
                remoteFolder = RemoteFolder(FolderServerId("drafts"), "drafts", FolderType.DRAFTS),
            ),
            sentSpecialFolderOption = SpecialFolderOption.Special(
                remoteFolder = RemoteFolder(FolderServerId("sent"), "sent", FolderType.SENT),
            ),
            spamSpecialFolderOption = SpecialFolderOption.Special(
                remoteFolder = RemoteFolder(FolderServerId("spam"), "spam", FolderType.SPAM),
            ),
            trashSpecialFolderOption = SpecialFolderOption.Special(
                remoteFolder = RemoteFolder(FolderServerId("trash"), "trash", FolderType.TRASH),
            ),
        )

        val OPTIONS = AccountOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
            checkFrequencyInMinutes = 15,
            messageDisplayCount = 25,
            showNotification = true,
        )

        val DISPLAY_OPTIONS = AccountDisplayOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
        )

        val SYNC_OPTIONS = AccountSyncOptions(
            checkFrequencyInMinutes = 15,
            messageDisplayCount = 25,
            showNotification = true,
        )
    }
}
