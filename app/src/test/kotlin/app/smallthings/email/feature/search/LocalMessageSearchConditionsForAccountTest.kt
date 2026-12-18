package app.smallthings.email.feature.search.legacy

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import kotlin.test.Test
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.sql.SqlWhereClause

class LocalMessageSearchConditionsForAccountTest {
    @Test
    fun `unified search binds each account folder and skips an account without it`() {
        val search = LocalMessageSearch.createUnifiedSearch(FolderRole.SENT)
        val folders = mapOf(FolderRole.INBOX to 1L, FolderRole.SENT to 2L)
        val scope = checkNotNull(search.conditionsForAccount { folders[it] })
        val query = scope.compile()
        assertThat(query.selection).isEqualTo("folder_id = ?")
        assertThat(query.selectionArgs).isEqualTo(listOf("2"))
        assertThat(search.conditionsForAccount { null }).isNull()
    }

    @Test
    fun `unified search removes integrate through OR and NOT but preserves other bindings`() {
        fun leaf(field: MessageSearchField, value: String, attribute: SearchAttribute) =
            SearchConditionTreeNode.Builder(SearchCondition(field, attribute, value)).build()
        val legacy = leaf(MessageSearchField.INTEGRATE, "1", SearchAttribute.EQUALS)
        val subject = leaf(MessageSearchField.SUBJECT, "in'voice", SearchAttribute.CONTAINS)
        val search = LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX)
        search.and(SearchConditionTreeNode.Builder(legacy).or(subject).not().build())
        val query = checkNotNull(search.conditionsForAccount { 7L }).compile()
        assertThat(query.selection).isEqualTo("(NOT (subject LIKE ?)) AND (folder_id = ?)")
        assertThat(query.selectionArgs).isEqualTo(listOf("%in'voice%", "7"))
    }

    @Test
    fun `unified search containing only legacy integrate has only the scope binding`() {
        val search = LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX).apply {
            and(MessageSearchField.INTEGRATE, "999", SearchAttribute.EQUALS)
        }
        val query = checkNotNull(search.conditionsForAccount { 1L }).compile()
        assertThat(query.selection).isEqualTo("folder_id = ?")
        assertThat(query.selectionArgs).isEqualTo(listOf("1"))
    }

    @Test
    fun `account search returns the unchanged root and does not ask for a folder`() {
        val search = LocalMessageSearch().apply { addAllowedFolder(1L) }
        val scope = checkNotNull(search.conditionsForAccount { error("Not used for account searches") })
        assertThat(scope.root).isSameInstanceAs(search.conditions)
        assertThat(scope.unifiedFolderId).isNull()
    }

    private fun AccountSearchPredicate.compile() =
        SqlWhereClause.Builder().withConditions(root).withinUnifiedFolder(unifiedFolderId).build()
}
