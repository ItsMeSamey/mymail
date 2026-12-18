package app.smallthings.email.feature.search.sql

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.legacy.api.SearchField
import app.smallthings.email.feature.search.legacy.api.SearchFieldType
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
