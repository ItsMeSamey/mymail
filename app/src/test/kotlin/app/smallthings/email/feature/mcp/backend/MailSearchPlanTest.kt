package app.smallthings.email.feature.mcp.backend

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class MailSearchPlanTest {
    @Test
    fun onlyPositionalArgumentsCarryLiteralSearchValuesInStableOrder() {
        val text = """%_\Aa😀'"""
        val query = MailQuery(folderId = 12, text = text, beforeId = 98, limit = 4)
        val scope = MailSearchPlan.scope(query)
        val args = MailSearchPlan.arguments(scope, query)

        assertContentEquals(arrayOf("12", "98", """%\%\_\\Aa😀'%""", """%\%\_\\Aa😀'%""",
            """%\%\_\\Aa😀'%""", """%\%\_\\Aa😀'%"""), args)
        assertEquals(6, MailSearchPlan.condition(scope).count { it == '?' })
        assertFalse(MailSearchPlan.condition(scope).contains(text))
        assertEquals("messages.id DESC LIMIT 5", MailSearchPlan.order(query.limit))
    }

    @Test
    fun emptyTextAndMissingFiltersBindNothingAndBoundaryLengthsRemainStrict() {
        val empty = MailQuery(text = "")
        assertEquals("1 = 1", MailSearchPlan.condition(MailSearchPlan.scope(empty)))
        assertTrue(MailSearchPlan.arguments(MailSearchPlan.scope(empty), empty).isEmpty())
        assertTrue(MailSearchPlan.admits(empty, 512L))
        assertFalse(MailSearchPlan.admits(empty, 513L))
        assertFalse(MailSearchPlan.admits(empty.copy(beforeId = 0), 512L))
        assertFalse(MailSearchPlan.admits(empty.copy(limit = 51), 0L))
        assertEquals(4L, MailTextPages.strictUtf8Size("😀"))
        kotlin.test.assertFailsWith<MailBackendException> { MailTextPages.strictUtf8Size("\uD800") }
    }
}
