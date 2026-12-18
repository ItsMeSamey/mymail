package app.smallthings.email.legacy.mail.store.imap

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.prop
import app.smallthings.email.legacy.mail.store.imap.SearchResponse.Companion.parse
import app.smallthings.email.core.common.exception.MessagingException
import kotlin.test.Test
import kotlin.test.assertFailsWith

class SearchResponseTest {
    @Test
    fun projectionsKeepPrefixAndAtomCountSeparateAcrossCommandWindows() {
        val rows = ImapResponseHelper.createImapResponseList(
            "* SEARCH bad 100", "* SEARCH -8 -3 malformed 8",
            *Array(65) { "* 1 EXISTS" }, "* SEARCH -7 -1", "A OK done",
        )
        kotlin.test.assertEquals(-8L, SearchResponse.firstUid(rows))
        kotlin.test.assertEquals(-1L, SearchResponse.highest(rows))
        kotlin.test.assertEquals(8, SearchResponse.countAtoms(rows))
        assertThat(parse(rows).numbers).containsExactly(-8L, -3L, -7L, -1L)
        kotlin.test.assertNull(SearchResponse.firstUid(emptyList()))
        kotlin.test.assertNull(SearchResponse.highest(ImapResponseHelper.createImapResponseList("* SEARCH")))
    }

    @Test
    fun strictCompletionAndDuplicateProofCrossBothBoundaries() {
        val prefix = Array(31) { "* 1 EXISTS" }
        val same = "* SEARCH" + " 17".repeat(256)
        fun strict(vararg tail: String) =
            SearchResponse.parseStrict(ImapResponseHelper.createImapResponseList(*prefix, *tail))

        kotlin.test.assertEquals("17", strict(same + " 17", "A OK done").uniqueUid())
        assertFailsWith<MessagingException> { strict(same + " 18", "A OK done").uniqueUid() }
        assertFailsWith<MessagingException> { strict(same, "* SEARCH", "A OK done") }
        assertFailsWith<MessagingException> { strict(same, "A OK done", "* 1 EXISTS") }
        assertFailsWith<MessagingException> { strict(same + " 01", "A OK done") }
        assertFailsWith<MessagingException> { strict() }
    }

    @Test
    fun strictSearchRequiresSuccessfulCompletionAndEveryUid() {
        fun strict(vararg lines: String) = SearchResponse.parseStrict(ImapResponseHelper.createImapResponseList(*lines))
        assertThat(strict("* SEARCH", "1 OK complete").numbers).isEmpty()
        assertThat(strict("* 3 EXISTS", "* SEARCH 17 20 4294967295", "1 OK complete").numbers)
            .containsExactly(17L, 20L, 4294967295L)
        for (line in listOf("* 2 EXISTS", "* SEARCH bad", "* SEARCH 17 bad 20", "* SEARCH 0",
            "* SEARCH 01", "* SEARCH 4294967296", "* SEARCH (17)")) {
            assertFailsWith<MessagingException> { strict(line, "1 OK complete") }
        }
        assertFailsWith<MessagingException> { strict("* SEARCH") }
        assertFailsWith<MessagingException> { strict("* SEARCH", "1 NO failed") }
        assertFailsWith<MessagingException> { strict("* SEARCH 17", "* SEARCH", "1 OK complete") }
        assertThat(parse(ImapResponseHelper.createImapResponseList("* SEARCH 17 bad 20")).numbers).containsExactly(17L)
    }

    @Test
    fun strictRejectsInvalidSuffixesButLegacyRestartsAtTheNextLine() {
        val responses = ImapResponseHelper.createImapResponseList(
            "* SEARCH 1 4294967295 +2 03 malformed 4",
            "* SEARCH -1 0 4294967296 2", "1 OK done",
        )
        assertThat(parse(responses).numbers).containsExactly(1L, 4294967295L, 2L, 3L, -1L, 0L, 4294967296L, 2L)
        for (value in listOf("+1", "1bad", "0", "01", "4294967296", "(3)", "1 2 3 invalid")) {
            assertFailsWith<MessagingException> {
                SearchResponse.parseStrict(ImapResponseHelper.createImapResponseList("* SEARCH $value", "1 OK done"))
            }
        }
        val same = SearchResponse.parseStrict(ImapResponseHelper.createImapResponseList("* SEARCH 4 4", "1 OK done"))
        kotlin.test.assertEquals("4", same.uniqueUid())
        val different = SearchResponse.parseStrict(ImapResponseHelper.createImapResponseList("* SEARCH 4 5", "1 OK done"))
        assertFailsWith<MessagingException> { different.uniqueUid() }
    }

    @Test
    fun parse_withSingleSearchResponse_shouldExtractNumbers() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList(
            "* SEARCH 1 2 3",
            "* 23 EXISTS",
            "* SEARCH 4",
            "1 OK SEARCH completed",
        )

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).containsExactly(1L, 2L, 3L, 4L)
    }

    @Test
    fun parse_withMultipleSearchResponses_shouldExtractNumbers() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList(
            "* SEARCH 1 2 3",
            "* 23 EXISTS",
            "* SEARCH 4",
            "1 OK SEARCH completed",
            "* SEARCH 5 6",
            "* 19 EXPUNGED",
            "* SEARCH 7",
            "2 OK SEARCH completed",
            "* SEARCH 8",
            "3 OK SEARCH completed",
        )

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L)
    }

    @Test
    fun parse_withSingleTaggedSearchResponse_shouldReturnEmptyList() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList("x SEARCH 7 8 9")

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).isEmpty()
    }

    @Test
    fun parse_withSingleTooShortResponse_shouldReturnEmptyList() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList("* SEARCH")

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).isEmpty()
    }

    @Test
    fun parse_withSingleNoSearchResponse_shouldReturnEmptyList() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList("* 23 EXPUNGE")

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).isEmpty()
    }

    @Test
    fun parse_withSingleSearchResponseContainingInvalidNumber_shouldReturnEmptyList() {
        // Arrange
        val imapResponses = ImapResponseHelper.createImapResponseList("* SEARCH A")

        // Act
        val result = parse(imapResponses)

        // Assert
        assertThat(result).prop(SearchResponse::numbers).isEmpty()
    }
}
