package app.smallthings.email.legacy.mailstore.folder

import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.storage.messages.AttachmentDatabaseFixture
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.createMessage
import app.smallthings.email.legacy.storage.messages.createRandomTempDirectory
import app.smallthings.email.legacy.storage.messages.readFolders
import org.junit.After
import org.junit.Before
import org.robolectric.annotation.SQLiteMode
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.LockableDatabase
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import app.smallthings.email.core.common.cache.TimeLimitedCache
import app.smallthings.email.core.common.exception.MessagingException
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(ExperimentalTime::class)
class DefaultOutboxFolderManagerTest : RobolectricTest() {
    private lateinit var fixture: AttachmentDatabaseFixture

    @Before
    fun open() {
        fixture = AttachmentDatabaseFixture(createRandomTempDirectory())
    }

    @After
    fun close() {
        fixture.close()
    }

    private val logger = TestLogger()

    @Test
    fun `getOutboxFolderId should return cached value when available`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId)
        val expectedFolderId = 123L
        val cache = TimeLimitedCache<AccountId, Long>()
        cache.set(accountId, expectedFolderId)
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.getOutboxFolderId(accountId, createIfMissing = true)

        // Assert
        assertThat(result).isEqualTo(expectedFolderId)
    }

    @Test
    fun `getOutboxFolderId should read from DB when not cached and folder exists`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId)
        val expectedId = 1L
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.getOutboxFolderId(accountId, createIfMissing = true)

        // Assert
        assertThat(result).isEqualTo(expectedId)
    }

    @Test
    fun `getOutboxFolderId should read from DB and refill cache when cached value expired`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val expectedFolderId = 42L
        val localStoreProvider = createLocalStoreProvider(accountId, folderId = expectedFolderId)
        val fakeClock = FakeClock(nowInstant = Clock.System.now())
        val cache = TimeLimitedCache<AccountId, Long>(clock = fakeClock)

        // Put a value into the cache and then advance time so it expires
        cache.set(accountId, 999L, expiresIn = 1.hours)
        fakeClock.advanceBy(2.hours)

        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.getOutboxFolderId(accountId, createIfMissing = false)

        // Assert: result is read from DB and cache is repopulated
        assertThat(result).isEqualTo(expectedFolderId)
        assertThat(cache.getValue(accountId)).isEqualTo(expectedFolderId)
    }

    @Test
    fun `getOutboxFolderId should create folder when not found and createIfMissing true`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId, folderId = null)
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        assertThat(subject.getOutboxFolderId(accountId, createIfMissing = false)).isEqualTo(-1L)
        val result = subject.getOutboxFolderId(accountId, createIfMissing = true)
        val row = fixture.sqlite.readFolders().single()
        assertThat(result).isEqualTo(checkNotNull(row.id))
        assertThat(row.visibleLimit).isEqualTo(100)
        assertThat(row.moreMessages).isEqualTo("unknown")
    }

    @Test
    fun `createOutboxFolder should return Success when LocalStore creates folder`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId, folderId = null)
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val outcome = subject.createOutboxFolder(accountId)

        // Assert
        assertThat(outcome.isSuccess).isTrue()
        val data = (outcome as Outcome.Success).data
        assertThat(data).isEqualTo(checkNotNull(fixture.sqlite.readFolders().single().id))
        assertThat((subject.createOutboxFolder(accountId) as Outcome.Success).data).isEqualTo(data)
        assertThat(fixture.sqlite.readFolders().size).isEqualTo(1)
    }

    @Test
    fun `createOutboxFolder should return Failure when LocalStore throws`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId, messagingException = MessagingException("boom"))
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val outcome = subject.createOutboxFolder(accountId)

        // Assert
        assertThat(outcome.isFailure).isTrue()
    }

    @Test
    fun `hasPendingMessages should return true when DB count is greater than zero`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId, pending = true)
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.hasPendingMessages(accountId)

        // Assert
        assertThat(result).isTrue()
    }

    @Test
    fun `hasPendingMessages should return false when DB count is zero`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(accountId)
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.hasPendingMessages(accountId)

        // Assert
        assertThat(result).isFalse()
    }

    @Test
    fun `hasPendingMessages should return false when DB throws MessagingException`() = runTest {
        // Arrange
        val accountId = AccountIdFactory.create()
        val localStoreProvider = createLocalStoreProvider(
            accountId = accountId,
            messagingException = MessagingException("db-fail"),
        )
        val cache = TimeLimitedCache<AccountId, Long>()
        val subject = DefaultOutboxFolderManager(
            logger = logger,
            localStoreProvider = localStoreProvider,
            outboxFolderIdCache = cache,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Act
        val result = subject.hasPendingMessages(accountId)

        // Assert
        assertThat(result).isFalse()
    }

    @Test
    fun `remote labels never claim local roles and partial setup rolls back`() {
        val db = fixture.sqlite
        db.createFolder(type = "outbox", isLocalOnly = false, serverId = "remote")
        val drafts = db.createFolder(type = "drafts", name = "Existing")
        assertThat(ThreadHeaderBackend.prepare(db, create = false)[0]).isEqualTo(-1L)
        val before = db.readFolders()
        db.execSQL("CREATE TRIGGER fail_sent BEFORE INSERT ON folders WHEN NEW.type='sent' " +
            "BEGIN SELECT RAISE(ABORT,'synthetic'); END")
        try {
            fixture.database.execute(true) { ThreadHeaderBackend.prepare(it, create = true, pop3 = true) }
            error("Expected folder creation to abort")
        } catch (_: android.database.sqlite.SQLiteException) {
            assertThat(db.readFolders()).isEqualTo(before)
        }
        db.execSQL("DROP TRIGGER fail_sent")
        fun prepare() = fixture.database.execute(true) { ThreadHeaderBackend.prepare(it, create = true, pop3 = true) }
        val ids = prepare()
        assertThat(prepare().toList()).isEqualTo(ids.toList())
        assertThat(ids[1]).isEqualTo(drafts)
        val local = db.readFolders().filter { it.isLocalOnly == 1 }.associateBy { it.id }
        assertThat(local.size).isEqualTo(4)
        assertThat(ids.map { local.getValue(it).type }).isEqualTo(listOf("outbox", "drafts", "sent", "trash"))
        assertThat(local.getValue(drafts).name).isEqualTo("Existing")
    }

    private fun createLocalStoreProvider(
        accountId: AccountId,
        folderId: Long? = 1L,
        pending: Boolean = false,
        messagingException: MessagingException? = null,
    ): LocalStoreProvider {
        val db = fixture.sqlite
        if (folderId != null) {
            db.execSQL("INSERT INTO folders(id,name,type,local_only) VALUES(?,'Outbox','outbox',1)", arrayOf(folderId))
            if (pending) db.createMessage(folderId)
        }
        val lock = if (messagingException == null) fixture.database else mock<LockableDatabase> {
            on { execute(any(), any<LockableDatabase.DbCallback<Any>>()) } doAnswer { throw messagingException }
        }
        val localStore = mock<LocalStore> { on { database } doReturn lock }
        return mock { on { getInstance(accountId) } doReturn localStore }
    }
}

@OptIn(ExperimentalTime::class)
private class FakeClock(var nowInstant: Instant) : Clock {
    override fun now(): Instant = nowInstant
    fun advanceBy(duration: Duration) {
        nowInstant += duration
    }
}
