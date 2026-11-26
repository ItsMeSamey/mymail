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
