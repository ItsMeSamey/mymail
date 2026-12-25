package app.smallthings.email.feature.search.legacy

import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.legacy.api.SearchField
import app.smallthings.email.feature.search.legacy.api.SearchFieldType
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test

class LocalMessageSearchTest {

    @Test
    fun `should create an empty search`() {
        // Arrange & Act
        val testSubject = LocalMessageSearch()

        // Assert
        assertThat(testSubject.id).isNull()
        assertThat(testSubject.type).isEqualTo(LocalMessageSearchType.Account)
        assertThat(testSubject.isManualSearch).isEqualTo(false)
        assertThat(testSubject.accountIds).isEmpty()
        assertThat(testSubject.leafSet).isEmpty()
        assertThat(testSubject.conditions).isNotNull()
    }

    @Test
    fun `should add account id`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val accountId = AccountIdFactory.create()

        // Act
        testSubject.addAccountId(accountId)

        // Assert
        assertThat(testSubject.accountIds.toList()).containsExactly(accountId)
    }

    @Test
    fun `should add condition with AND operator`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")

        // Act
        val result = testSubject.and(condition)

        // Assert
        assertThat(result).isNotNull()
        assertThat(result.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(result.condition).isEqualTo(condition)
        assertThat(testSubject.leafSet).hasSize(1)
        assertThat(testSubject.conditions).isEqualTo(result)
    }

    @Test
    fun `should add condition with OR operator`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")

        // Act
        val result = testSubject.or(condition)

        // Assert
        assertThat(result).isNotNull()
        assertThat(result.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(result.condition).isEqualTo(condition)
        assertThat(testSubject.leafSet).hasSize(1)
        assertThat(testSubject.conditions).isEqualTo(result)
    }

    @Test
    fun `should add multiple conditions with AND operator`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test1")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "test2")

        // Act
        testSubject.and(condition1)
        val result = testSubject.and(condition2)

        // Assert
        assertThat(result).isNotNull()
        assertThat(result.operator).isEqualTo(SearchConditionTreeNode.Operator.AND)
        assertThat(testSubject.leafSet).hasSize(2)

        // Verify both conditions are in the leaf set
        val conditions = testSubject.leafSet.mapNotNull { it.condition }
        assertThat(conditions).contains(condition1)
        assertThat(conditions).contains(condition2)
    }

    @Test
    fun `should add multiple conditions with OR operator`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test1")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "test2")

        // Act
        testSubject.or(condition1)
        val result = testSubject.or(condition2)

        // Assert
        assertThat(result).isNotNull()
        assertThat(result.operator).isEqualTo(SearchConditionTreeNode.Operator.OR)
        assertThat(testSubject.leafSet).hasSize(2)

        // Verify both conditions are in the leaf set
        val conditions = testSubject.leafSet.mapNotNull { it.condition }
        assertThat(conditions).contains(condition1)
        assertThat(conditions).contains(condition2)
    }

    @Test
    fun `should add allowed folder`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val folderId = 123L

        // Act
        testSubject.addAllowedFolder(folderId)

        // Assert
        assertThat(testSubject.folderIds.toList()).containsExactly(folderId)
    }

    @Test
    fun `should return empty list when no folder conditions exist`() {
        // Arrange
        val testSubject = LocalMessageSearch()

        // Act
        val result = testSubject.folderIds

        // Assert
        assertThat(result).isEmpty()
    }

    @Test
    fun `should return remote search arguments when subject condition exists`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val searchValue = "test query"
        testSubject.and(MessageSearchField.SUBJECT, searchValue, SearchAttribute.CONTAINS)

        // Act
        val result = testSubject.remoteSearchArguments

        // Assert
        assertThat(result).isEqualTo(searchValue)
    }

    @Test
    fun `should return remote search arguments when sender condition exists`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        val searchValue = "test@example.com"
        testSubject.and(MessageSearchField.SENDER, searchValue, SearchAttribute.CONTAINS)

        // Act
        val result = testSubject.remoteSearchArguments

        // Assert
        assertThat(result).isEqualTo(searchValue)
    }

    @Test
    fun `should return null for remote search arguments when no relevant conditions exist`() {
        // Arrange
        val testSubject = LocalMessageSearch()
        testSubject.and(MessageSearchField.FLAGGED, "1", SearchAttribute.EQUALS)

        // Act
        val result = testSubject.remoteSearchArguments

        // Assert
        assertThat(result).isEqualTo(null)
    }

    @Test
    fun `should return true for searchAllAccounts when no accounts are added`() {
        // Arrange
        val testSubject = LocalMessageSearch()

        // Act
        val result = testSubject.searchAllAccounts()

        // Assert
        assertThat(result).isTrue()
    }

    @Test
    fun `should return default condition when conditions is null`() {
        // Arrange
        val testSubject = LocalMessageSearch()

        // Act
        val result = testSubject.conditions

        // Assert
        assertThat(result).isNotNull()
        assertThat(result.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(result.condition).isNotNull()
        assertThat(result.condition?.field).isEqualTo(MessageSearchField.SUBJECT)
        assertThat(result.condition?.attribute).isEqualTo(SearchAttribute.CONTAINS)
        assertThat(result.condition?.value).isEqualTo("")
    }
}

class SearchConditionTreeNodeTest {

    data class TestSearchField(
        override val fieldName: String,
        override val fieldType: SearchFieldType,
        override val customQueryTemplate: String? = null,
    ) : SearchField

    @Test
    fun `should create a node with a condition`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")

        // Act
        val node = SearchConditionTreeNode.Builder(condition).build()

        // Assert
        assertThat(node.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.condition).isEqualTo(condition)
        assertThat(node.left).isEqualTo(null)
        assertThat(node.right).isEqualTo(null)
    }

    @Test
    fun `should create a node with AND operator`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")

        // Act
        val node = SearchConditionTreeNode.Builder(condition1)
            .and(condition2)
            .build()

        // Assert
        assertThat(node.operator).isEqualTo(SearchConditionTreeNode.Operator.AND)
        assertThat(node.condition).isEqualTo(null)
        assertThat(node.left).isNotNull()
        assertThat(node.right).isNotNull()

        // Left node should be the first condition
        assertThat(node.left?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.left?.condition).isEqualTo(condition1)

        // Right node should be the second condition
        assertThat(node.right?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.right?.condition).isEqualTo(condition2)
    }

    @Test
    fun `should create a node with OR operator`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")

        // Act
        val node = SearchConditionTreeNode.Builder(condition1)
            .or(condition2)
            .build()

        // Assert
        assertThat(node.operator).isEqualTo(SearchConditionTreeNode.Operator.OR)
        assertThat(node.condition).isEqualTo(null)
        assertThat(node.left).isNotNull()
        assertThat(node.right).isNotNull()

        // Left node should be the first condition
        assertThat(node.left?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.left?.condition).isEqualTo(condition1)

        // Right node should be the second condition
        assertThat(node.right?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.right?.condition).isEqualTo(condition2)
    }

    @Test
    fun `should create a complex tree with nested conditions`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")
        val condition3 = SearchCondition(MessageSearchField.FLAGGED, SearchAttribute.EQUALS, "1")

        // Act
        val node = SearchConditionTreeNode.Builder(condition1)
            .and(
                SearchConditionTreeNode.Builder(condition2)
                    .or(condition3)
                    .build(),
            )
            .build()

        // Assert
        assertThat(node.operator).isEqualTo(SearchConditionTreeNode.Operator.AND)
        assertThat(node.condition).isEqualTo(null)
        assertThat(node.left).isNotNull()
        assertThat(node.right).isNotNull()

        // Left node should be the first condition
        assertThat(node.left?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.left?.condition).isEqualTo(condition1)

        // Right node should be an OR node
        assertThat(node.right?.operator).isEqualTo(SearchConditionTreeNode.Operator.OR)
        assertThat(node.right?.condition).isEqualTo(null)

        // Right node's left child should be condition2
        assertThat(node.right?.left?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.right?.left?.condition).isEqualTo(condition2)

        // Right node's right child should be condition3
        assertThat(node.right?.right?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.right?.right?.condition).isEqualTo(condition3)
    }

    @Test
    fun `should collect all leaf nodes`() {
        // Arrange
        val condition1 = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val condition2 = SearchCondition(MessageSearchField.SENDER, SearchAttribute.CONTAINS, "example.com")
        val condition3 = SearchCondition(MessageSearchField.FLAGGED, SearchAttribute.EQUALS, "1")

        val node = SearchConditionTreeNode.Builder(condition1)
            .and(
                SearchConditionTreeNode.Builder(condition2)
                    .or(condition3)
                    .build(),
            )
            .build()

        // Act
        val leafSet = node.getLeafSet()

        // Assert
        assertThat(leafSet.size).isEqualTo(3)

        // The leaf set should contain nodes with all three conditions
        val conditions = leafSet.mapNotNull { it.condition }
        assertThat(conditions).contains(condition1)
        assertThat(conditions).contains(condition2)
        assertThat(conditions).contains(condition3)
    }

    @Test
    fun `should create a node with NOT operator`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")

        // Act
        val node = SearchConditionTreeNode.Builder(condition)
            .not()
            .build()

        // Assert
        assertThat(node.operator).isEqualTo(SearchConditionTreeNode.Operator.NOT)
        assertThat(node.condition).isEqualTo(null)
        assertThat(node.left).isNotNull()
        assertThat(node.right).isEqualTo(null)

        // Left node should be the condition
        assertThat(node.left?.operator).isEqualTo(SearchConditionTreeNode.Operator.CONDITION)
        assertThat(node.left?.condition).isEqualTo(condition)
    }

    @Test
    fun `should throw exception when adding condition with custom field and non-CONTAINS attribute`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val builder = SearchConditionTreeNode.Builder(condition)

        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "custom_query_template",
        )

        // Act & Assert
        assertFailure {
            builder.and(SearchCondition(customField, SearchAttribute.EQUALS, "test value"))
        }.isInstanceOf<IllegalStateException>()
    }

    @Test
    fun `should throw exception when adding condition with custom field and non-CONTAINS attribute using or`() {
        // Arrange
        val condition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "test")
        val builder = SearchConditionTreeNode.Builder(condition)

        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "custom_query_template",
        )

        // Act & Assert
        assertFailure {
            builder.or(SearchCondition(customField, SearchAttribute.EQUALS, "test value"))
        }.isInstanceOf<IllegalStateException>()
    }

    @Test
    fun `should throw exception when adding node with invalid condition`() {
        // Arrange
        val customField = TestSearchField(
            fieldName = "test_custom_field",
            fieldType = SearchFieldType.CUSTOM,
            customQueryTemplate = "custom_query_template",
        )
        val validCondition = SearchCondition(MessageSearchField.SUBJECT, SearchAttribute.CONTAINS, "valid")
        val validBuilder = SearchConditionTreeNode.Builder(validCondition)

        // Add an invalid condition to the builder
        val invalidCondition = SearchCondition(customField, SearchAttribute.EQUALS, "invalid")

        // Act & Assert
        // This should throw an exception when trying to add the invalid condition to the builder
        assertFailure {
            validBuilder.and(invalidCondition)
        }.isInstanceOf<IllegalStateException>()
    }
}
