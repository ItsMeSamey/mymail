package app.smallthings.email.legacy.mail.store.imap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.prop
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.folders.FolderFetcherException
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.folders.RemoteFolder
import app.smallthings.email.legacy.mail.store.imap.ImapResponseHelper.createImapResponseList
import app.smallthings.email.legacy.mail.testing.security.FakeTrustManager
import app.smallthings.email.legacy.mail.testing.security.SimpleTrustedSocketFactory
import kotlin.test.Test

class ImapFolderFetcherTest {
    private val fakeTrustManager = FakeTrustManager()
    private val trustedSocketFactory = SimpleTrustedSocketFactory(fakeTrustManager)
    private val fakeImapStore = FakeImapStore()
    private val folderFetcher = ImapFolderFetcher(
        trustedSocketFactory = trustedSocketFactory,
        oAuth2TokenProviderFactory = null,
        clientInfoAppName = "irrelevant",
        clientInfoAppVersion = "irrelevant",
        imapStoreFactory = { _, _, _, _ ->
            fakeImapStore
        },
    )
    private val serverSettings = ServerSettings(
        type = "imap",
        host = "irrelevant",
        port = 9999,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.PLAIN,
        username = "irrelevant",
        password = "irrelevant",
        clientCertificateAlias = null,
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = true,
            pathPrefix = null,
            useCompression = false,
            sendClientInfo = false,
        ),
    )

    @Suppress("LongMethod")
    @Test
    fun `regular folder list`() {
        fakeImapStore.getFoldersAction = {
            listOf(
                FolderListItem(
                    serverId = "INBOX",
                    name = "INBOX",
                    type = FolderType.INBOX,
                ),
                FolderListItem(
                    serverId = "[Gmail]/All Mail",
                    name = "[Gmail]/All Mail",
                    type = FolderType.ARCHIVE,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Drafts",
                    name = "[Gmail]/Drafts",
                    type = FolderType.DRAFTS,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Important",
                    name = "[Gmail]/Important",
                    type = FolderType.REGULAR,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Sent Mail",
                    name = "[Gmail]/Sent Mail",
                    type = FolderType.SENT,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Spam",
                    name = "[Gmail]/Spam",
                    type = FolderType.SPAM,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Starred",
                    name = "[Gmail]/Starred",
                    type = FolderType.REGULAR,
                ),
                FolderListItem(
                    serverId = "[Gmail]/Trash",
                    name = "[Gmail]/Trash",
                    type = FolderType.TRASH,
                ),
            )
        }

        val folders = folderFetcher.getFolders(serverSettings, authStateStorage = null)

        assertThat(folders).containsExactly(
            RemoteFolder(
                serverId = FolderServerId("INBOX"),
                displayName = "INBOX",
                type = FolderType.INBOX,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/All Mail"),
                displayName = "[Gmail]/All Mail",
                type = FolderType.ARCHIVE,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Drafts"),
                displayName = "[Gmail]/Drafts",
                type = FolderType.DRAFTS,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Important"),
                displayName = "[Gmail]/Important",
                type = FolderType.REGULAR,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Sent Mail"),
                displayName = "[Gmail]/Sent Mail",
                type = FolderType.SENT,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Spam"),
                displayName = "[Gmail]/Spam",
                type = FolderType.SPAM,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Starred"),
                displayName = "[Gmail]/Starred",
                type = FolderType.REGULAR,
            ),
            RemoteFolder(
                serverId = FolderServerId("[Gmail]/Trash"),
                displayName = "[Gmail]/Trash",
                type = FolderType.TRASH,
            ),
        )
        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `authentication error should throw FolderFetcherException with server message`() {
        fakeImapStore.getFoldersAction = {
            throw AuthenticationFailedException(message = "Authentication failed", messageFromServer = "Server error")
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isEqualTo("Server error")

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `NegativeImapResponseException should throw FolderFetcherException with reply text as messageFromServer`() {
        fakeImapStore.getFoldersAction = {
            throw NegativeImapResponseException(
                message = "irrelevant",
                responses = createImapResponseList("x NO [NOPERM] Access denied"),
            )
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isEqualTo("Access denied")

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }

    @Test
    fun `unexpected exception should throw FolderFetcherException`() {
        fakeImapStore.getFoldersAction = {
            error("unexpected")
        }

        assertFailure {
            folderFetcher.getFolders(serverSettings, authStateStorage = null)
        }.isInstanceOf<FolderFetcherException>()
            .prop(FolderFetcherException::messageFromServer).isNull()

        assertThat(fakeImapStore.hasOpenConnections).isFalse()
    }
}
