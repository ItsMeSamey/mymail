package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.AccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.Account
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateAccountName.ValidateAccountNameError
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateDisplayName.ValidateDisplayNameError
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateEmailSignature.ValidateEmailSignatureError
import app.smallthings.email.core.common.mail.AccountMailboxError
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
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
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "user",
            password = "password",
            clientCertificateAlias = null,
        )

        val OUTGOING_SETTINGS = ServerSettings(
            type = "smtp",
            host = "smtp.example.com",
            port = 465,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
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
            showNotification = true,
        )

        val DISPLAY_OPTIONS = AccountDisplayOptions(
            accountName = "accountName",
            displayName = "displayName",
            emailSignature = null,
        )

        val SYNC_OPTIONS = AccountSyncOptions(
            checkFrequencyInMinutes = 15,
            showNotification = true,
        )
    }
}

class FakeFolderFetcher(
    private val folders: List<RemoteFolder> = emptyList(),
) : FolderFetcher {
    override fun getFolders(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): List<RemoteFolder> = folders
}

class GetSpecialFolderOptionsTest {

    @Test
    fun `should fail when no incoming server settings found`() = runTest {
        val testSubject = createTestSubject(
            accountStateRepository = InMemoryAccountStateRepository(
                state = AccountState(
                    incomingServerSettings = null,
                ),
            ),
        )

        assertFailure { testSubject() }
            .isInstanceOf<IllegalStateException>()
            .hasMessage("No incoming server settings available")
    }

    @Test
    fun `should map remote folders to Folders`() = runTest {
        val testSubject = createTestSubject(
            folderFetcher = FakeFolderFetcher(folders = FOLDERS),
            accountStateRepository = InMemoryAccountStateRepository(
                state = AccountState(
                    incomingServerSettings = SERVER_SETTINGS,
                ),
            ),
        )

        val folders = testSubject()

        assertThat(folders.archiveSpecialFolderOptions).containsExactly(
            *getArrayOfFolders(
                SpecialFolderOption.Special(
                    remoteFolder = ARCHIVE_FOLDER_1,
                    isAutomatic = true,
                ),
            ),
        )
        assertThat(folders.draftsSpecialFolderOptions).containsExactly(
            *getArrayOfFolders(
                SpecialFolderOption.Special(
                    remoteFolder = DRAFTS_FOLDER_1,
                    isAutomatic = true,
                ),
            ),
        )
        assertThat(folders.sentSpecialFolderOptions).containsExactly(
            *getArrayOfFolders(
                SpecialFolderOption.Special(
                    remoteFolder = SENT_FOLDER_1,
                    isAutomatic = true,
                ),
            ),
        )
        assertThat(folders.spamSpecialFolderOptions).containsExactly(
            *getArrayOfFolders(
                SpecialFolderOption.Special(
                    remoteFolder = SPAM_FOLDER_1,
                    isAutomatic = true,
                ),
            ),
        )
        assertThat(folders.trashSpecialFolderOptions).containsExactly(
            *getArrayOfFolders(
                SpecialFolderOption.Special(
                    remoteFolder = TRASH_FOLDER_1,
                    isAutomatic = true,
                ),
            ),
        )
    }

    @Test
    fun `should map remote folders to Folders and take first special folder for type`() = runTest {
        val testSubject = createTestSubject(
            folderFetcher = FakeFolderFetcher(
                folders = listOf(
                    ARCHIVE_FOLDER_2,
                    ARCHIVE_FOLDER_1,
                    DRAFTS_FOLDER_2,
                    DRAFTS_FOLDER_1,
                    SENT_FOLDER_2,
                    SENT_FOLDER_1,
                    SPAM_FOLDER_2,
                    SPAM_FOLDER_1,
                    TRASH_FOLDER_2,
                    TRASH_FOLDER_1,
                    REGULAR_FOLDER_1,
                    REGULAR_FOLDER_2,
                ),
            ),
            accountStateRepository = InMemoryAccountStateRepository(
                state = AccountState(
                    incomingServerSettings = SERVER_SETTINGS,
                ),
            ),
        )

        val folders = testSubject()

        assertThat(folders.archiveSpecialFolderOptions[0]).isEqualTo(
            SpecialFolderOption.Special(
                remoteFolder = ARCHIVE_FOLDER_1,
                isAutomatic = true,
            ),
        )
        assertThat(folders.draftsSpecialFolderOptions[0]).isEqualTo(
            SpecialFolderOption.Special(
                remoteFolder = DRAFTS_FOLDER_1,
                isAutomatic = true,
            ),
        )
        assertThat(folders.sentSpecialFolderOptions[0]).isEqualTo(
            SpecialFolderOption.Special(
                remoteFolder = SENT_FOLDER_1,
                isAutomatic = true,
            ),
        )
        assertThat(folders.spamSpecialFolderOptions[0]).isEqualTo(
            SpecialFolderOption.Special(
                remoteFolder = SPAM_FOLDER_1,
                isAutomatic = true,
            ),
        )
        assertThat(folders.trashSpecialFolderOptions[0]).isEqualTo(
            SpecialFolderOption.Special(
                remoteFolder = TRASH_FOLDER_1,
                isAutomatic = true,
            ),
        )
    }

    @Test
    fun `should map remote folders to Folders when no special folder present`() = runTest {
        val testSubject = createTestSubject(
            folderFetcher = FakeFolderFetcher(
                folders = listOf(
                    REGULAR_FOLDER_1,
                    REGULAR_FOLDER_2,
                ),
            ),
            accountStateRepository = InMemoryAccountStateRepository(
                state = AccountState(
                    incomingServerSettings = SERVER_SETTINGS,
                ),
            ),
        )
        val expectedSpecialFolderOptions = listOf(
            SpecialFolderOption.None(isAutomatic = true),
            SpecialFolderOption.None(),
            SpecialFolderOption.Regular(REGULAR_FOLDER_1),
            SpecialFolderOption.Regular(REGULAR_FOLDER_2),
        ).toTypedArray()

        val folders = testSubject()

        assertThat(folders.archiveSpecialFolderOptions).containsExactly(
            *expectedSpecialFolderOptions,
        )
        assertThat(folders.draftsSpecialFolderOptions).containsExactly(
            *expectedSpecialFolderOptions,
        )
        assertThat(folders.sentSpecialFolderOptions).containsExactly(
            *expectedSpecialFolderOptions,
        )
        assertThat(folders.spamSpecialFolderOptions).containsExactly(
            *expectedSpecialFolderOptions,
        )
        assertThat(folders.trashSpecialFolderOptions).containsExactly(
            *expectedSpecialFolderOptions,
        )
    }

    @Test
    fun `only a native suggestion for every special role permits automatic setup`() = runTest {
        val roles = listOf(FolderType.ARCHIVE, FolderType.DRAFTS, FolderType.SENT, FolderType.SPAM, FolderType.TRASH)
        for (missing in (0 until (1 shl roles.size))) {
            val present = FOLDERS.filter { folder ->
                val slot = roles.indexOf(folder.type)
                slot < 0 || missing and (1 shl slot) == 0
            }
            val options = createTestSubject(
                folderFetcher = FakeFolderFetcher(folders = present),
                accountStateRepository = InMemoryAccountStateRepository(AccountState(incomingServerSettings = SERVER_SETTINGS)),
            )()
            assertThat(options.automaticSelectionComplete).isEqualTo(missing == 0)
        }
    }

    @Test
    fun `native discovery and setup agree when wire order differs from Android folder order`() {
        val expected = listOf(FolderType.TRASH, FolderType.SENT, FolderType.DRAFTS, FolderType.SPAM, FolderType.ARCHIVE)
        val flags = listOf("\\Trash", "\\Sent", "\\Drafts", "\\Junk", "\\Archive")
        val wire = FolderRoleBackend.discover("test.invalid", false, flags.indices.toList(),
            { "opaque-$it" }, { listOf(flags[it]) })
        val roles = wire.map { FolderType.fromNativeRole(it) }
        assertThat(roles).isEqualTo(expected)
        // Real native preview must use the same stable type, not the Android ordinal.
        val preview = FolderRoleBackend.preview(roles.indices.reversed().toList()) { roles[it] }
        expected.forEachIndexed { index, type -> assertThat(preview[type]).isEqualTo(index) }
    }

    private companion object {
        fun createTestSubject(
            folderFetcher: FolderFetcher = FakeFolderFetcher(),
            accountStateRepository: AccountStateRepository = InMemoryAccountStateRepository(),
        ): suspend () -> SpecialFolderOptions {
            val subject = GetSpecialFolderOptions(folderFetcher)
            return {
                val account = accountStateRepository.getState()
                val operation = checkNotNull(accountStateRepository.bindServerOperation(account))
                subject.loadFor(account, operation)
            }
        }

        val ARCHIVE_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Archive"),
            displayName = "Archive",
            type = FolderType.ARCHIVE,
        )

        val ARCHIVE_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Archive2"),
            displayName = "Archive2",
            type = FolderType.ARCHIVE,
        )

        val DRAFTS_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Drafts"),
            displayName = "Drafts",
            type = FolderType.DRAFTS,
        )

        val DRAFTS_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Drafts2"),
            displayName = "Drafts2",
            type = FolderType.DRAFTS,
        )

        val SENT_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Sent"),
            displayName = "Sent",
            type = FolderType.SENT,
        )

        val SENT_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Sent2"),
            displayName = "Sent2",
            type = FolderType.SENT,
        )

        val SPAM_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Spam"),
            displayName = "Spam",
            type = FolderType.SPAM,
        )

        val SPAM_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Spam2"),
            displayName = "Spam2",
            type = FolderType.SPAM,
        )

        val TRASH_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Trash"),
            displayName = "Trash",
            type = FolderType.TRASH,
        )

        val TRASH_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Trash2"),
            displayName = "Trash2",
            type = FolderType.TRASH,
        )

        val REGULAR_FOLDER_1 = RemoteFolder(
            serverId = FolderServerId("Regular1"),
            displayName = "Regular1",
            type = FolderType.REGULAR,
        )

        val REGULAR_FOLDER_2 = RemoteFolder(
            serverId = FolderServerId("Regular2"),
            displayName = "Regular2",
            type = FolderType.REGULAR,
        )

        val INBOX_FOLDER = RemoteFolder(FolderServerId("INBOX"), "Z Inbox", FolderType.INBOX)
        val OUTBOX_FOLDER = RemoteFolder(FolderServerId("Outbox"), "Outbox", FolderType.OUTBOX)

        val FOLDERS = listOf(
            OUTBOX_FOLDER,
            ARCHIVE_FOLDER_1,
            DRAFTS_FOLDER_1,
            SENT_FOLDER_1,
            SPAM_FOLDER_1,
            TRASH_FOLDER_1,
            REGULAR_FOLDER_1,
            REGULAR_FOLDER_2,
            INBOX_FOLDER,
        )

        fun getArrayOfFolders(defaultSpecialFolderOption: SpecialFolderOption?): Array<SpecialFolderOption> {
            return listOfNotNull(
                defaultSpecialFolderOption,
                SpecialFolderOption.None(),
                SpecialFolderOption.Special(remoteFolder = INBOX_FOLDER),
                SpecialFolderOption.Special(
                    remoteFolder = ARCHIVE_FOLDER_1,
                ),
                SpecialFolderOption.Special(
                    remoteFolder = DRAFTS_FOLDER_1,
                ),
                SpecialFolderOption.Special(remoteFolder = OUTBOX_FOLDER),
                SpecialFolderOption.Regular(REGULAR_FOLDER_1),
                SpecialFolderOption.Regular(REGULAR_FOLDER_2),
                SpecialFolderOption.Special(
                    remoteFolder = SENT_FOLDER_1,
                ),
                SpecialFolderOption.Special(
                    remoteFolder = SPAM_FOLDER_1,
                ),
                SpecialFolderOption.Special(
                    remoteFolder = TRASH_FOLDER_1,
                ),
            ).toTypedArray()
        }

        val SERVER_SETTINGS = ServerSettings(
            type = "imap",
            host = "imap.example.org",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            username = "example",
            password = "password",
            clientCertificateAlias = null,
            authenticationType = AuthType.PLAIN,
        )
    }
}

class ValidateAccountNameTest {

    private val testSubject = ValidateAccountName()

    @Test
    fun `should succeed when account name is set`() {
        val result = testSubject.execute("account name")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when account name is empty`() {
        val result = testSubject.execute("")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when account name is blank`() {
        val result = testSubject.execute(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateAccountNameError.BlankAccountName>()
    }
}

class ValidateConfigurationApprovalTest {

    private val testSubject = ValidateConfigurationApproval()

    @Test
    fun `should succeed when auto discovery is approved and trusted`() {
        val result = testSubject.execute(isApproved = true, isAutoDiscoveryTrusted = true)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when auto discovery not approved but is trusted`() {
        val result = testSubject.execute(isApproved = false, isAutoDiscoveryTrusted = true)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when auto discovery is approved but not trusted`() {
        val result = testSubject.execute(isApproved = true, isAutoDiscoveryTrusted = false)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when auto discovery is not approved and not trusted`() {
        val result = testSubject.execute(isApproved = false, isAutoDiscoveryTrusted = false)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateConfigurationApproval.ValidateConfigurationApprovalError.ApprovalRequired>()
    }

    @Test
    fun `should succeed when auto discovery isApproved null and is trusted`() {
        val result = testSubject.execute(isApproved = null, isAutoDiscoveryTrusted = true)

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when auto discovery is isApproved null and is not trusted`() {
        val result = testSubject.execute(isApproved = null, isAutoDiscoveryTrusted = false)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateConfigurationApproval.ValidateConfigurationApprovalError.ApprovalRequired>()
    }

    @Test
    fun `should fail when auto discovery is approved and trusted is null`() {
        val result = testSubject.execute(isApproved = false, isAutoDiscoveryTrusted = null)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateConfigurationApproval.ValidateConfigurationApprovalError.ApprovalRequired>()
    }

    @Test
    fun `should fail when auto discovery is not approved and trusted is null`() {
        val result = testSubject.execute(isApproved = false, isAutoDiscoveryTrusted = null)

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateConfigurationApproval.ValidateConfigurationApprovalError.ApprovalRequired>()
    }
}

class ValidateDisplayNameTest {

    private val testSubject = ValidateDisplayName()

    @Test
    fun `should succeed when display name is set`() {
        val result = testSubject.execute("display name")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when display name is empty`() {
        val result = testSubject.execute("")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateDisplayNameError.EmptyDisplayName>()
    }

    @Test
    fun `should fail when display name is blank`() {
        val result = testSubject.execute(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateDisplayNameError.EmptyDisplayName>()
    }
}

class ValidateEmailAddressTest {

    @Test
    fun `should succeed when email address is valid`() {
        val result = MailboxNative.validateAccount("test@example.com")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when email address is blank`() {
        val result = MailboxNative.validateAccount(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Blank)
    }

    @Test
    fun `should fail when email address is using unnecessary quoting in local part`() {
        val result = MailboxNative.validateAccount("\"local-part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when email address requires quoted local part`() {
        val result = MailboxNative.validateAccount("\"local part\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part is empty`() {
        val result = MailboxNative.validateAccount("\"\"@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv4 literal`() {
        val result = MailboxNative.validateAccount("user@[255.0.100.23]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when domain part contains IPv6 literal`() {
        val result = MailboxNative.validateAccount("user@[IPv6:2001:0db8:0000:0000:0000:ff00:0042:8329]")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.NotAllowed)
    }

    @Test
    fun `should fail when local part contains non-ASCII character`() {
        val result = MailboxNative.validateAccount("töst@domain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when domain contains non-ASCII character`() {
        val result = MailboxNative.validateAccount("test@dömain.example")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.InvalidOrUnsupported)
    }

    @Test
    fun `should fail when email address is invalid`() {
        val result = MailboxNative.validateAccount("test")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isEqualTo(AccountMailboxError.Invalid)
    }
}

class ValidateEmailSignatureTest {

    private val testSubject = ValidateEmailSignature()

    @Test
    fun `should succeed when email signature is set`() {
        val result = testSubject.execute("email signature")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should succeed when email signature is empty`() {
        val result = testSubject.execute("")

        assertThat(result).isInstanceOf<Outcome.Success<Unit>>()
    }

    @Test
    fun `should fail when email signature is blank`() {
        val result = testSubject.execute(" ")

        assertThat(result).isInstanceOf<Outcome.Failure<ValidationError>>()
            .prop(Outcome.Failure<ValidationError>::error)
            .isInstanceOf<ValidateEmailSignatureError.BlankEmailSignature>()
    }
}
