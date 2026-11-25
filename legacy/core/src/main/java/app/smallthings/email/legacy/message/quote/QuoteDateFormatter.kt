package app.smallthings.email.legacy.message.quote

import java.text.DateFormat
import java.util.Date
import java.util.TimeZone

/**
 * Convert a date into a locale-specific date string suitable for use in a header for a quoted message.
 */
class QuoteDateFormatter {

    fun format(date: Date?, hideTimeZone: Boolean): String {
        if (date == null) return ""
        return try {
            val dateFormat = createDateFormat(hideTimeZone)
            dateFormat.format(date)
        } catch (e: Exception) {
            ""
        }
    }

    private fun createDateFormat(hideTimeZone: Boolean): DateFormat {
        return DateFormat.getDateTimeInstance(DATE_STYLE, TIME_STYLE).apply {
            if (hideTimeZone) {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }
    }

    companion object {
        private const val DATE_STYLE = DateFormat.LONG
        private const val TIME_STYLE = DateFormat.LONG
    }
}
