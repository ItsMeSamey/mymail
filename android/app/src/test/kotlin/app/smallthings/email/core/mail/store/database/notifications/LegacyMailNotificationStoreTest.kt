package app.smallthings.email.legacy.storage.notifications

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import app.smallthings.email.legacy.notification.NotificationStoreOperation
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.storage.messages.AttachmentDatabaseFixture
import app.smallthings.email.legacy.storage.messages.createRandomTempDirectory
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.readMessages
import app.smallthings.email.legacy.storage.messages.createMessage
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test

private const val FOLDER_ID = 1L

class LegacyMailNotificationStoreTest : RobolectricTest() {
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var store: LegacyMailNotificationStore
    private val accountId = AccountIdFactory.of("00000000-0000-4000-0000-000000000000")
    private lateinit var fixture: AttachmentDatabaseFixture
    private var refreshes = 0
    private var messageIdOne: Long = 0
    private var messageIdTwo: Long = 0

    @Before
    fun setUp() {
        Log.logger = TestLogger()

        fixture = AttachmentDatabaseFixture(createRandomTempDirectory())
        sqliteDatabase = fixture.sqlite
        check(sqliteDatabase.createFolder() == FOLDER_ID)
        store = LegacyMailNotificationStore(accountId, fixture.database) {
            check(!sqliteDatabase.inTransaction())
            refreshes++
        }
        messageIdOne = sqliteDatabase.createMessage(folderId = FOLDER_ID, uid = "uid-1")
        messageIdTwo = sqliteDatabase.createMessage(folderId = FOLDER_ID, uid = "uid-2")
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `add notification`() {
        val operations = listOf(
            NotificationStoreOperation.Add(
                messageReference = createMessageReference("uid-1"),
                notificationId = 42,
                timestamp = 23L,
            ),
        )

        store.persistNotificationChanges(operations)

        val notifications = sqliteDatabase.readNotifications()
        assertThat(notifications).hasSize(1)
        val notification = notifications.first()
        assertThat(notification.messageId).isEqualTo(messageIdOne)
        assertThat(notification.notificationId).isEqualTo(42)
        assertThat(notification.timestamp).isEqualTo(23L)
    }

    @Test
    fun `replace notification when adding`() {
        sqliteDatabase.createNotification(messageId = messageIdOne, notificationId = 10, timestamp = 20L)
        val operations = listOf(
            NotificationStoreOperation.ChangeToInactive(createMessageReference("uid-1"), 10, 20L),
            NotificationStoreOperation.Add(
                messageReference = createMessageReference("uid-2"),
                notificationId = 10,
                timestamp = 30L,
            ),
        )

        store.persistNotificationChanges(operations)

        val notifications = sqliteDatabase.readNotifications()
        assertThat(notifications).hasSize(2)
        val originalNotification = notifications.first { it.messageId == messageIdOne }
        assertThat(originalNotification.notificationId).isNull()
        assertThat(originalNotification.timestamp).isEqualTo(20L)
        val newNotification = notifications.first { it.messageId == messageIdTwo }
        assertThat(newNotification.notificationId).isEqualTo(10)
        assertThat(newNotification.timestamp).isEqualTo(30L)
    }

    @Test
    fun `remove notification`() {
        sqliteDatabase.createNotification(messageId = messageIdOne, notificationId = 10, timestamp = 20L)
        val operations = listOf(
            NotificationStoreOperation.Remove(createMessageReference("uid-1"), 10, 20L),
        )

        store.persistNotificationChanges(operations)

        val notifications = sqliteDatabase.readNotifications()
        assertThat(notifications).isEmpty()
    }

    @Test
    fun `replace notification when removing`() {
        sqliteDatabase.createNotification(messageId = messageIdOne, notificationId = null, timestamp = 20L)
        sqliteDatabase.createNotification(messageId = messageIdTwo, notificationId = 23, timestamp = 21L)
        val operations = listOf(
            NotificationStoreOperation.Remove(createMessageReference("uid-2"), 23, 21L),
            NotificationStoreOperation.ChangeToActive(
                messageReference = createMessageReference("uid-1"),
                notificationId = 23,
                timestamp = 20L,
            ),
        )

        store.persistNotificationChanges(operations)

        val notifications = sqliteDatabase.readNotifications()
        assertThat(notifications).hasSize(1)
        val notification = notifications.first()
        assertThat(notification.messageId).isEqualTo(messageIdOne)
        assertThat(notification.notificationId).isEqualTo(23)
        assertThat(notification.timestamp).isEqualTo(20L)
    }

    @Test
    fun `new flags share the writer and publish once after commit`() {
        val add = NotificationStoreOperation.Add(createMessageReference("uid-1"), 10, 22L)
        check(store.persistNotificationChanges(listOf(add), true))
        assertThat(sqliteDatabase.readMessages().sumOf { checkNotNull(it.newMessage) }).isEqualTo(1)
        check(store.persistNotificationChanges(listOf(NotificationStoreOperation.Remove(add.messageReference, 10, 22L)), true))
        assertThat(sqliteDatabase.readMessages().sumOf { checkNotNull(it.newMessage) }).isEqualTo(0)
        assertThat(refreshes).isEqualTo(2)
    }

    @Test
    fun `reject a live discard and prune only a matching tombstone in the same transaction`() {
        val ref = createMessageReference("uid-2")
        sqliteDatabase.createNotification(messageId = messageIdTwo, notificationId = null, timestamp = 20L)
        val discard = NotificationStoreOperation.Remove(ref, null, 20L, stale = true)
        check(!store.persistRemoval(true) { stale ->
            check(!stale(ref, 20L))
            listOf(discard)
        })
        assertThat(sqliteDatabase.readNotifications()).hasSize(1)
        sqliteDatabase.execSQL("UPDATE messages SET deleted=1 WHERE id=?", arrayOf<Any>(messageIdTwo))
        check(!store.persistRemoval(true) { stale ->
            stale(ref, 21L)
            error("Mismatched timestamp must abort")
        })
        check(store.persistRemoval(true) { stale ->
            check(stale(ref, 20L))
            listOf(discard)
        })
        assertThat(sqliteDatabase.readNotifications()).isEmpty()
        assertThat(refreshes).isEqualTo(0)
    }

    @Test
    fun `stale slot in second change aborts the earlier flag and notification`() {
        sqliteDatabase.createNotification(messageId = messageIdTwo, notificationId = 23, timestamp = 21L)
        val add = NotificationStoreOperation.Add(createMessageReference("uid-1"), 10, 22L)
        val stale = NotificationStoreOperation.Remove(createMessageReference("uid-2"), 23, 20L)
        assertThat(store.persistNotificationChanges(listOf(add, stale), true)).isEqualTo(false)
        assertThat(sqliteDatabase.readNotifications().single().messageId).isEqualTo(messageIdTwo)
        assertThat(sqliteDatabase.readMessages().sumOf { checkNotNull(it.newMessage) }).isEqualTo(0)
        assertThat(refreshes).isEqualTo(0)
    }

    @Test
    fun `refuse ambient writes, foreign accounts and ambiguous messages`() {
        val ref = createMessageReference("uid-1")
        val add = NotificationStoreOperation.Add(ref, 10, 22L)
        fixture.database.execute(true) {
            assertThat(store.persistNotificationChanges(listOf(add), true)).isEqualTo(false)
        }
        val other = add.copy(messageReference = ref.copy(accountId = AccountIdFactory.create()))
        assertThat(store.persistNotificationChanges(listOf(other), true)).isEqualTo(false)
        sqliteDatabase.createMessage(folderId = FOLDER_ID, uid = "uid-1")
        assertThat(store.persistNotificationChanges(listOf(add), true)).isEqualTo(false)
        assertThat(sqliteDatabase.readNotifications()).isEmpty()
        assertThat(refreshes).isEqualTo(0)
    }

    private fun createMessageReference(uid: String): MessageReference {
        return MessageReference(accountId = AccountIdFactory.of("00000000-0000-4000-0000-000000000000"), FOLDER_ID, uid)
    }
}
