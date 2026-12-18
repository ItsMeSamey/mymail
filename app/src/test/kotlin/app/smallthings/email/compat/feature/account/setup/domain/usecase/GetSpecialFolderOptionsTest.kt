package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.AccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import kotlinx.coroutines.test.runTest
import org.junit.Test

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
