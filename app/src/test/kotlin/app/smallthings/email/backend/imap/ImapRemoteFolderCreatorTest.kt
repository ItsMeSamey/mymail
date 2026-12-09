package app.smallthings.email.backend.imap

import assertk.assertAll
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import app.smallthings.email.legacy.backend.imap.TestImapFolder
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.store.imap.FolderListItem
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import kotlinx.coroutines.test.runTest
import app.smallthings.email.backend.api.folder.RegularFolderCreation
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test

class ImapRemoteFolderCreatorTest {
    private val logger = TestLogger()

    @Test
    fun `guarded creation only hands off a missing mailbox after admission`() = runTest {
        val events = mutableListOf<String>()
        var exists = true
        val folder = object : TestImapFolder("Synthetic") {
            override fun exists(): Boolean {
                events.add("exists")
                return exists
            }
            override fun create(folderType: FolderType): Boolean {
                events.add("create")
                return true
            }
        }
        val subject = ImapRemoteFolderCreator(logger, FakeImapStore(folder))
        val id = FolderServerId("Synthetic")
        assertThat(subject.createRegular(id) { error("existing mailbox reached gate") }).isEqualTo(RegularFolderCreation.ALREADY_EXISTS)
        exists = false
        val denied = runCatching { subject.createRegular(id) { error("revoked") } }.exceptionOrNull()
        assertThat(denied?.message).isEqualTo("revoked")
        assertThat(subject.createRegular(id) { events.add("admit") }).isEqualTo(RegularFolderCreation.CREATED)
        assertThat(events).isEqualTo(listOf("exists", "exists", "exists", "admit", "create"))
    }

    @Test
    fun `only owned guarded creation closes its store on success and failure`() = runTest {
        val id = FolderServerId("Synthetic")
        var preflightFailure = false
        val folder = object : TestImapFolder(id.serverId) {
            override fun exists(): Boolean {
                check(!preflightFailure) { "synthetic preflight failure" }
                return false
            }
            override fun create(folderType: FolderType): Boolean = true
        }
        val store = FakeImapStore(folder)
        val owned = ImapRemoteFolderCreator(logger, store, ownsStoreForRegularCreation = true)
        assertThat(owned.createRegular(id) {}).isEqualTo(RegularFolderCreation.CREATED)
        val denial = runCatching { owned.createRegular(id) { error("revoked") } }.exceptionOrNull()
        assertThat(denial?.message).isEqualTo("revoked")
        preflightFailure = true
        val failure = runCatching { owned.createRegular(id) { error("unexpected admission") } }.exceptionOrNull()
        assertThat(failure?.message).isEqualTo("synthetic preflight failure")
        assertThat(store.closeCalls).isEqualTo(3)

        preflightFailure = false
        assertThat(owned.create(id, mustCreate = false, folderType = FolderType.ARCHIVE).isSuccess).isTrue()
        assertThat(ImapRemoteFolderCreator(logger, store).createRegular(id) {}).isEqualTo(RegularFolderCreation.CREATED)
        assertThat(store.closeCalls).isEqualTo(3)
    }

    @Test
    fun `when mustCreate true and folder exists, should return Error AlreadyExists`() = runTest {
        // Arrange
        val folderServerId = FolderServerId("New Folder")
        val fakeFolder = object : TestImapFolder(folderServerId.serverId) {
            override fun exists(): Boolean = true
        }
        val imapStore = FakeImapStore(fakeFolder)
        val sut = ImapRemoteFolderCreator(logger, imapStore)

        // Act
        val outcome = sut.create(folderServerId, mustCreate = true)

        // Assert
        assertAll {
            assertThat(outcome.isFailure).isTrue()
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<RemoteFolderCreationOutcome.Error>>()
                .prop("error") { it.error }
                .isEqualTo(RemoteFolderCreationOutcome.Error.AlreadyExists)
        }
    }

    @Test
    fun `when mustCreate false and folder exists, should return AlreadyExists`() = runTest {
        // Arrange
        val folderServerId = FolderServerId("New Folder")
        val fakeFolder = object : TestImapFolder(folderServerId.serverId) {
            override fun exists(): Boolean = true
        }
        val imapStore = FakeImapStore(fakeFolder)
        val sut = ImapRemoteFolderCreator(logger, imapStore)

        // Act
        val outcome = sut.create(folderServerId, mustCreate = false)

        // Assert
        assertAll {
            assertThat(outcome.isSuccess).isTrue()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<RemoteFolderCreationOutcome.Success>>()
                .prop("data") { it.data }
                .isEqualTo(RemoteFolderCreationOutcome.Success.AlreadyExists)
        }
    }

    @Test
    fun `when folder does not exist and creation succeeds, should return Created`() = runTest {
        // Arrange
        val folderServerId = FolderServerId("New Folder")
        val fakeFolder = object : TestImapFolder(folderServerId.serverId) {
            override fun exists(): Boolean = false
            override fun create(folderType: FolderType): Boolean = true
        }
        val imapStore = FakeImapStore(fakeFolder)
        val sut = ImapRemoteFolderCreator(logger, imapStore)

        // Act
        val outcome = sut.create(folderServerId, mustCreate = true)

        // Assert
        assertAll {
            assertThat(outcome.isSuccess).isTrue()
            assertThat(outcome)
                .isInstanceOf<Outcome.Success<RemoteFolderCreationOutcome.Success>>()
                .prop("data") { it.data }
                .isEqualTo(RemoteFolderCreationOutcome.Success.Created)
        }
    }

    @Test
    fun `when folder does not exist and creation fails, should return FailedToCreateRemoteFolder`() = runTest {
        // Arrange
        val folderServerId = FolderServerId("New Folder")
        val fakeFolder = object : TestImapFolder(folderServerId.serverId) {
            override fun exists(): Boolean = false
            override fun create(folderType: FolderType): Boolean = false
        }
        val imapStore = FakeImapStore(fakeFolder)
        val sut = ImapRemoteFolderCreator(logger, imapStore)

        // Act
        val outcome = sut.create(folderServerId, mustCreate = true)

        // Assert
        assertAll {
            assertThat(outcome.isFailure).isTrue()
            assertThat(outcome)
                .isInstanceOf<Outcome.Failure<FailedToCreateRemoteFolder>>()
                .prop("error") { it.error }
                .isInstanceOf<FailedToCreateRemoteFolder>()
                .prop(FailedToCreateRemoteFolder::reason)
                .isEqualTo("Failed to create folder on remote server.")
        }
    }
}

private class FakeImapStore(
    private val folder: TestImapFolder,
) : ImapStore {
    override val combinedPrefix: String?
        get() = throw NotImplementedError("combinedPrefix not implemented")

    override fun checkSettings() {
        throw NotImplementedError("checkSettings not implemented")
    }

    override fun getFolder(name: String): ImapFolder = folder

    override fun getFolders(): List<FolderListItem> {
        throw NotImplementedError("getFolders not implemented")
    }

    var closeCalls = 0
        private set

    override fun closeAllConnections() {
        closeCalls++
    }

    override fun fetchImapPrefix() {
        throw NotImplementedError("fetchImapPrefix not implemented")
    }
}
