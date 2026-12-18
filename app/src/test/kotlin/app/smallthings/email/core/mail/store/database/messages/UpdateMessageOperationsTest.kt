package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import app.smallthings.email.legacy.storage.RobolectricTest
import org.junit.After
import org.junit.Before
import org.junit.Test

class UpdateMessageOperationsTest : RobolectricTest() {
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var updateMessageOperations: UpdateMessageOperations

    @Before
    fun setUp() {
        fixture = AttachmentDatabaseFixture(createRandomTempDirectory())
        sqliteDatabase = fixture.sqlite
        check(sqliteDatabase.createFolder() == 1L)
        updateMessageOperations = UpdateMessageOperations(fixture.database, "synthetic-account")
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    private lateinit var fixture: AttachmentDatabaseFixture

    @Test
    fun `clear new message state`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", newMessage = true)
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", newMessage = false)

        updateMessageOperations.clearNewMessageState()

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(2)

        for (message in messages) {
            assertThat(message.newMessage).isEqualTo(0)
        }
    }
}
