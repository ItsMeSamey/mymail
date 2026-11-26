package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.core.common.exception.MessagingException

internal class SearchResponse private constructor(
    /**
     * @return A list of numbers from the SEARCH response(s).
     */
    val numbers: List<Long>,
) {
    companion object {
        @JvmStatic
        fun parse(responses: List<ImapResponse>): SearchResponse {
            val numbers = mutableListOf<Long>()

            for (response in responses) {
                parseSingleLine(response, numbers)
            }

            return SearchResponse(numbers)
        }

        /** For a single UID SEARCH command whose result is disclosed as definitive. */
        fun parseStrict(responses: List<ImapResponse>): SearchResponse {
            val completion = responses.singleOrNull { it.isTagged }
            if (completion == null || completion !== responses.lastOrNull() ||
                !ImapResponseParser.equalsIgnoreCase(completion.firstOrNull(), Responses.OK)
            ) throw MessagingException("Incomplete UID search response")

            val search = responses.singleOrNull {
                !it.isTagged && !it.isContinuationRequested &&
                    ImapResponseParser.equalsIgnoreCase(it.firstOrNull(), Responses.SEARCH)
            } ?: throw MessagingException("Missing or ambiguous UID search response")
            val numbers = search.drop(1).map { atom ->
                val text = atom as? String
                val uid = text?.toLongOrNull()
                if (uid == null || uid !in 1..0xffffffffL || uid.toString() != text) {
                    throw MessagingException("Invalid UID search response")
                }
                uid
            }
            return SearchResponse(numbers)
        }

        private fun parseSingleLine(response: ImapResponse, numbers: MutableList<Long>) {
            if (response.isTagged ||
                response.size < 2 ||
                !ImapResponseParser.equalsIgnoreCase(
                    response[0],
                    Responses.SEARCH,
                )
            ) {
                return
            }

            val end = response.size
            for (i in 1..<end) {
                try {
                    val number = response.getLong(i)
                    numbers.add(number)
                } catch (_: NumberFormatException) {
                    return
                }
            }
        }
    }
}
