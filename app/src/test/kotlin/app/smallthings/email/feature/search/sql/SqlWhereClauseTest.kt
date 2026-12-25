package app.smallthings.email.feature.search.sql

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.legacy.api.SearchField
import app.smallthings.email.feature.search.legacy.api.SearchFieldType
import app.smallthings.email.legacy.storage.RobolectricTest
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SqlWhereClauseTest {

    data class TestSearchField(
        override val fieldName: String,
        override val fieldType: SearchFieldType,
        override val customQueryTemplate: String? = null,
    ) : SearchField

    @Test
    fun `operator-like content and NUL stay in positional values`() {
        val value = "é\u0000' OR ?"
        val root = SearchConditionTreeNode.Builder(
            SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, value),
        ).and(SearchCondition(MessageSearchField.ID, SearchAttribute.EQUALS, "2")).build()
        val plan = SqlWhereClause.Builder().withConditions(root).build()
        assertThat(plan.selection).isEqualTo("(subject LIKE ?) AND (id = ?)")
        assertThat(plan.selectionArgs).isEqualTo(listOf("%$value%", "2"))
    }

    @Test
    fun pinnedUidBindsExactlyBeforeTheExistingSearchArguments() {
        val uid = "%_\u0000' OR ?"
        val term = "find_é"
        val root = SearchConditionTreeNode.Builder(
            SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, term),
        ).and(SearchCondition(MessageSearchField.ID, SearchAttribute.EQUALS, "2")).build()
        val plan = SqlWhereClause.Builder().withPinnedMessage(uid, 42).withConditions(root).build()

        assertThat(plan.selection).isEqualTo("(uid = ? AND folder_id = ?) OR ((subject LIKE ?) AND (id = ?))")
        assertThat(plan.selectionArgs).isEqualTo(listOf(uid, "42", "%$term%", "2"))
    }

    @Test
    fun fusedRowsKeepOpaqueArgumentsAndGroupProofOfSplitPlan() {
        val account = AccountIdFactory.create()
        val uid = "%_\u0000A"
        val root = SearchConditionTreeNode.Builder(
            SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "é%_"),
        ).and(SearchCondition(MessageSearchField.FOLDER, SearchAttribute.EQUALS, "42")).build()
        val builder = SqlWhereClause.Builder().withConditions(root).withPinnedMessage(uid, 42)
        val split = builder.build()
        val order = "COALESCE(date, 0) DESC, id DESC"
        for (grouped in listOf(false, true)) {
            val fused = builder.messageRows(account, grouped, order)
            assertThat(fused.accountId).isEqualTo(account)
            assertThat(fused.grouped).isEqualTo(grouped)
            assertThat(fused.sql).isEqualTo(LocalQuery.statement(if (grouped) 4 else 3, split.selection, order))
            assertThat(fused.arguments.toList()).isEqualTo(listOf(uid, "42", "%é%_%", "42"))
            assertThat(fused.arguments.toList()).isEqualTo(split.selectionArgs)
        }
        val thread = MessageRowsQuery.forThread(account, Long.MAX_VALUE, order)
        assertThat(thread.sql).isEqualTo(LocalQuery.statement(3, "threads.root = ?", order))
        assertThat(thread.arguments.toList()).isEqualTo(listOf(Long.MAX_VALUE.toString()))
        assertThat(thread.grouped).isEqualTo(false)
    }

    @Test
    fun emptyUidIsStillBoundAndAReaderPinCannotChangeCounts() {
        val builder = SqlWhereClause.Builder().withPinnedMessage("", 0)
        val plan = builder.build()
        assertThat(plan.selection).isEqualTo("(uid = ? AND folder_id = ?) OR (1)")
        assertThat(plan.selectionArgs).isEqualTo(listOf("", "0"))
        assertFailure { builder.counts() }.isInstanceOf(IllegalArgumentException::class)
    }

    @Test
    fun `should build correct SQL query for NOT operator`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val node = SearchConditionTreeNode.Builder(condition)
            .not()
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("NOT (subject LIKE ?)")
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("%test%")
    }

    @Test
    fun `should build correct SQL query for complex expression with NOT operator`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")

        val node = SearchConditionTreeNode.Builder(condition1)
            .and(condition2)
            .not()
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("NOT ((subject LIKE ?) AND (sender_list LIKE ?))")
        assertThat(result.selectionArgs).hasSize(2)
        assertThat(result.selectionArgs[0]).isEqualTo("%test%")
        assertThat(result.selectionArgs[1]).isEqualTo("%example.com%")
    }

    @Test
    fun `should build correct SQL query for NOT operator combined with AND`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")
        val condition3 = SearchCondition(MessageSearchField.FLAGGED, SearchAttribute.EQUALS, "1")

        val node = SearchConditionTreeNode.Builder(condition1)
            .not()
            .and(condition2)
            .and(condition3)
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("((NOT (subject LIKE ?)) AND (sender_list LIKE ?)) AND (flagged = ?)")
        assertThat(result.selectionArgs).hasSize(3)
        assertThat(result.selectionArgs[0]).isEqualTo("%test%")
        assertThat(result.selectionArgs[1]).isEqualTo("%example.com%")
        assertThat(result.selectionArgs[2]).isEqualTo("1")
    }

    @Test
    fun `should build correct SQL query for NOT operator combined with OR`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")
        val condition3 = SearchCondition(MessageSearchField.FLAGGED, SearchAttribute.EQUALS, "1")

        val node = SearchConditionTreeNode.Builder(condition1)
            .not()
            .or(condition2)
            .or(condition3)
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("((NOT (subject LIKE ?)) OR (sender_list LIKE ?)) OR (flagged = ?)")
        assertThat(result.selectionArgs).hasSize(3)
        assertThat(result.selectionArgs[0]).isEqualTo("%test%")
        assertThat(result.selectionArgs[1]).isEqualTo("%example.com%")
        assertThat(result.selectionArgs[2]).isEqualTo("1")
    }

    @Test
    fun `should build correct SQL query for multiple NOT operators`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")

        val node = SearchConditionTreeNode.Builder(condition1)
            .not()
            .and(
                SearchConditionTreeNode.Builder(condition2)
                    .not()
                    .build(),
            )
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("(NOT (subject LIKE ?)) AND (NOT (sender_list LIKE ?))")
        assertThat(result.selectionArgs).hasSize(2)
        assertThat(result.selectionArgs[0]).isEqualTo("%test%")
        assertThat(result.selectionArgs[1]).isEqualTo("%example.com%")
    }

    @Test
    fun `should build correct SQL query for NOT operator with MESSAGE_CONTENTS field`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.MESSAGE_CONTENTS, SearchAttribute.CONTAINS, "test content")
        val node = SearchConditionTreeNode.Builder(condition)
            .not()
            .build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo(
            "NOT (messages.id IN (SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?))",
        )
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("test content")
    }

    @Test
    fun `should build correct SQL query for TEXT field type`() {
        // Arrange
        val textField = TestSearchField("test_text_field", SearchFieldType.TEXT)
        val condition = SearchCondition(textField, SearchAttribute.CONTAINS, "test value")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("test_text_field LIKE ?")
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("%test value%")
    }

    @Test
    fun `should build correct SQL query for NUMBER field type with EQUALS attribute`() {
        // Arrange
        val numberField = TestSearchField("test_number_field", SearchFieldType.NUMBER)
        val condition = SearchCondition(numberField, SearchAttribute.EQUALS, "42")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("test_number_field = ?")
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("42")
    }

    @Test
    fun `should build correct SQL query for NUMBER field type with NOT_EQUALS attribute`() {
        // Arrange
        val numberField = TestSearchField("test_number_field", SearchFieldType.NUMBER)
        val condition = SearchCondition(numberField, SearchAttribute.NOT_EQUALS, "42")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection).isEqualTo("test_number_field != ?")
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("42")
    }

    @Test
    fun `should build correct SQL query for CUSTOM field type with custom query template`() {
        // Arrange
        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "custom_table.id IN (SELECT id FROM custom_table WHERE custom_column MATCH ?)",
        )
        val condition = SearchCondition(customField, SearchAttribute.CONTAINS, "custom value")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act
        val result = SqlWhereClause.Builder()
            .withConditions(node)
            .build()

        // Assert
        assertThat(result.selection)
            .isEqualTo("custom_table.id IN (SELECT id FROM custom_table WHERE custom_column MATCH ?)")
        assertThat(result.selectionArgs).hasSize(1)
        assertThat(result.selectionArgs[0]).isEqualTo("custom value")
    }

    @Test
    fun `should throw exception for CUSTOM field type without custom query template`() {
        // Arrange
        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = null,
        )
        val condition = SearchCondition(customField, SearchAttribute.CONTAINS, "custom value")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act & Assert
        assertFailure {
            SqlWhereClause.Builder()
                .withConditions(node)
                .build()
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should throw exception for CUSTOM field type with empty custom query template`() {
        // Arrange
        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "",
        )
        val condition = SearchCondition(customField, SearchAttribute.CONTAINS, "custom value")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act & Assert
        assertFailure {
            SqlWhereClause.Builder()
                .withConditions(node)
                .build()
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should throw exception for CUSTOM field type with non-CONTAINS attribute`() {
        // Arrange
        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "custom_query",
        )
        val condition = SearchCondition(customField, SearchAttribute.EQUALS, "custom value")
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Act & Assert
        assertFailure {
            SqlWhereClause.Builder()
                .withConditions(node)
                .build()
        }.isInstanceOf<IllegalArgumentException>()
    }
}

class StoreSqlTest : RobolectricTest() {
    @Test
    fun attachmentIdAllocationReservesRollbackHighWaterAndSignalsOverflow() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE message_parts(id INTEGER PRIMARY KEY)")
            fun next(retained: Long): Long = db.compileStatement(StoreSql.NEXT_PART_ID.sql).use { stmt ->
                stmt.bindLong(1, retained)
                stmt.simpleQueryForLong()
            }
            assertEquals(1L, next(0))
            val wide = (1L shl 32) + 3
            db.execSQL("INSERT INTO message_parts(id) VALUES(?)", arrayOf(wide))
            assertEquals(wide + 1, next(0))
            assertEquals(wide + 8, next(wide + 7))
            assertEquals(0L, next(Long.MAX_VALUE))
            db.execSQL("INSERT INTO message_parts(id) VALUES(?)", arrayOf(Long.MAX_VALUE))
            assertEquals(0L, next(0))
            db.compileStatement(StoreSql.PART_ID_IN_USE.sql).use { stmt ->
                stmt.bindLong(1, wide)
                assertEquals(1L, stmt.simpleQueryForLong())
                stmt.bindLong(1, wide + 1)
                assertEquals(0L, stmt.simpleQueryForLong())
            }
        }
    }

    @Test
    fun gmailRepairUsesLegacyLiteralOrderAndNeverChangesProviderIdentity() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE folders(id INTEGER PRIMARY KEY, name TEXT, server_id TEXT)")
            val names = listOf("[Gmail]/Sent", "☃/[Google Mail]/[Gmail]/A", "[gMaIl]/Drafts", "Exact [?]", null)
            names.forEach { name ->
                db.compileStatement("INSERT INTO folders(name,server_id) VALUES(?,?)").use { row ->
                    if (name == null) row.bindNull(1) else row.bindString(1, name)
                    row.bindString(2, "[Gmail]/server")
                    row.executeInsert()
                }
            }
            db.execSQL(StoreSql.REPAIR_GMAIL_LABEL.sql)
            db.rawQuery("SELECT name,server_id FROM folders ORDER BY id", null).use { rows ->
                for (expected in listOf("Sent", "☃/A", "[gMaIl]/Drafts", "Exact [?]", null)) {
                    assertTrue(rows.moveToNext())
                    assertEquals(expected, rows.getString(0))
                    assertEquals("[Gmail]/server", rows.getString(1))
                }
            }
        }
    }

    @Test
    fun flagsHaveExactlyFourDedicatedWritesAndOrderedExtraTokens() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, read,flagged,answered,forwarded,deleted,flags)")
            db.execSQL("INSERT INTO messages(id,deleted) VALUES(1,1)")
            val columns = listOf(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED)
            val dedicated = columns + Flag.DELETED
            val masks = listOf(0, 0xffff, 0xaaaa, 0x5555) + Flag.entries.map { 1 shl it.ordinal }
            for (bits in masks) {
                val enabled = Flag.entries.filter { bits and (1 shl it.ordinal) != 0 }
                assertEquals(1, StoreSql.FLAGS.change(db, bits, 1L))
                db.rawQuery("SELECT read,flagged,answered,forwarded,deleted,flags FROM messages", null).use { row ->
                    assertTrue(row.moveToFirst())
                    columns.forEachIndexed { i, flag -> assertEquals(if (flag in enabled) 1 else 0, row.getInt(i)) }
                    assertEquals(1, row.getInt(4))
                    assertEquals(enabled.filterNot { it in dedicated }.joinToString(",") { it.name }, row.getString(5))
                }
            }
        }
    }

    @Test
    fun markersAndReceiptsRemainDistinctAndStaleBindingsDoNotDiscardNewerData() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE pending_commands(id INTEGER PRIMARY KEY, command TEXT, data TEXT)")
            db.execSQL("CREATE TABLE account_extra_values(name TEXT PRIMARY KEY, value_text TEXT)")
            val payload = "quoted'?,☃"
            val id = StoreSql.ENQUEUE.insert(db, "transfer", payload)
            val second = StoreSql.ENQUEUE.insert(db, "replace", "old")
            assertEquals(0, StoreSql.BIND_REVIEW.change(db, "bound", id, "transfer", "other"))
            assertEquals(1, StoreSql.BIND_REVIEW.change(db, "bound", id, "transfer", payload))
            assertEquals(0, StoreSql.DISCARD.change(db, id, "transfer", payload))
            assertEquals(1, StoreSql.DISCARD.change(db, id, "transfer", "bound"))
            assertEquals(0, StoreSql.REPLACE.change(db, "new", second, "other"))
            assertEquals(1, StoreSql.REPLACE.change(db, "new", second, "replace"))
            db.rawQuery(StoreSql.NEXT.sql, arrayOf(id.toString(), "2")).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(second, row.getLong(0))
                assertEquals("new", row.getString(2))
            }
            StoreSql.MARK_EMPTY_REVIEW.insert(db, 1L, "generation")
            StoreSql.MARK_EMPTY_REVIEW.insert(db, Long.MAX_VALUE, "wide")
            StoreSql.MARK.insert(db, "reviewedTransfer/1", "receipt")
            db.rawQuery(StoreSql.READ_EMPTY_REVIEW.sql, arrayOf(Long.MAX_VALUE.toString())).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("wide", row.getString(0))
            }
            assertEquals(1, StoreSql.FORGET_EMPTY_REVIEW.change(db, Long.MAX_VALUE))
            assertEquals(1, StoreSql.CLEAR_EMPTY_REVIEWS.change(db))
            db.rawQuery(FolderSql.ACCOUNT_TEXT.sql, arrayOf("reviewedTransfer/1")).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("receipt", row.getString(0))
            }
        }
    }
}
