package app.smallthings.email.legacy.message.html

import app.smallthings.email.backend.MailNativeLibrary

/**
 * Extract sections from a plain text email.
 *
 * A section consists of all consecutive lines of the same quote depth. Quote characters and spaces at the beginning of
 * a line are stripped and not part of the section's content.
 *
 * ### Example:
 *
 * ```
 * On 2018-01-25 Alice <alice@example.com> wrote:
 * > Hi Bob
 *
 * Hi Alice
 * ```
 *
 * This message consists of three sections with the following contents:
 * * `On 2018-01-25 Alice <alice@example.com> wrote:`
 * * `Hi Bob`
 * * `Hi Alice`
 */
class EmailSectionExtractor private constructor(val text: String) {
    fun extract(): List<EmailSection> = extract(text)

    companion object {
        fun extract(text: String): List<EmailSection> {
            if ('>' !in text) return listOf(EmailSection(text, 0))

            MailNativeLibrary.load()
            val spans = sectionSpans(text)
            val sections = mutableListOf<EmailSection>()
            var start = 0
            while (start < spans.size) {
                val depth = spans[start]
                var end = start + 3
                while (end < spans.size && spans[end] == depth) end += 3
                sections.add(EmailSection.fromSpans(text, depth, spans, start, end))
                start = end
            }
            return sections
        }

        @JvmStatic private external fun sectionSpans(text: String): IntArray
    }
}
