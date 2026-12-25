package app.smallthings.email.legacy.ui.helper

import android.content.Context
import android.text.format.DateUtils
import android.text.format.DateUtils.FORMAT_ABBREV_MONTH
import android.text.format.DateUtils.FORMAT_ABBREV_WEEKDAY
import android.text.format.DateUtils.FORMAT_NUMERIC_DATE
import android.text.format.DateUtils.FORMAT_SHOW_DATE
import android.text.format.DateUtils.FORMAT_SHOW_TIME
import android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY
import android.text.format.DateUtils.FORMAT_SHOW_YEAR
import android.util.LruCache
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toLocalDateTime

object DisplayAddressHelper {
    fun shouldShowRecipients(
        account: LegacyAccount,
        folderId: Long,
        isInOutbox: Boolean,
    ): Boolean {
        return when (folderId) {
            account.inboxFolderId -> false
            account.archiveFolderId -> false
            account.spamFolderId -> false
            account.trashFolderId -> false
            account.sentFolderId -> true
            account.draftsFolderId -> true
            else -> isInOutbox
        }
    }
}

/**
 * Formatter to describe timestamps as a time relative to now.
 *
 * @param context The context to use for formatting dates.
 * @param clock The clock to use for getting the current time.
 */
class RelativeDateTimeFormatter(
    private val context: Context,
    private val clock: Clock,
) {
    private data class CalendarLabel(
        val date: LocalDate,
        val flags: Int,
        val timeZone: TimeZone,
        val locales: LocaleListCompat,
        val defaultLocale: Locale,
    )

    // The formatter belongs to this screen. Date-only rows on the same local day share one ICU result.
    private val calendarLabels = LruCache<CalendarLabel, String>(64)

    /**
     * Format a date using the given [dateTimeFormat].
     *
     * @param timestamp The timestamp to format.
     * @param dateTimeFormat The date format to use.
     */
    fun formatDate(
        timestamp: Long,
        dateTimeFormat: MessageListDateTimeFormat,
    ): String {
        if (dateTimeFormat == MessageListDateTimeFormat.Full) {
            val flags = FORMAT_SHOW_TIME or FORMAT_SHOW_DATE or FORMAT_SHOW_YEAR or FORMAT_NUMERIC_DATE
            return DateUtils.formatDateRange(context, timestamp, timestamp, flags)
        }

        val timeZone = TimeZone.currentSystemDefault()
        val date = Instant.fromEpochMilliseconds(timestamp).toLocalDateTime(timeZone)
        if (dateTimeFormat == MessageListDateTimeFormat.ISO) return isoDateTimeFormat.format(date.toJavaLocalDateTime())

        val now = clock.now().toLocalDateTime(timeZone)
        val flags = when {
            date.isSameDayAs(now) -> return DateUtils.formatDateRange(context, timestamp, timestamp, FORMAT_SHOW_TIME)
            date.isWithinPastSevenDaysOf(now) -> FORMAT_SHOW_WEEKDAY or FORMAT_ABBREV_WEEKDAY
            date.isSameYearAs(now) -> FORMAT_SHOW_DATE or FORMAT_ABBREV_MONTH
            else -> FORMAT_SHOW_DATE or FORMAT_SHOW_YEAR or FORMAT_NUMERIC_DATE
        }
        val key = CalendarLabel(
            date.date, flags, timeZone, ConfigurationCompat.getLocales(context.resources.configuration), Locale.getDefault(),
        )
        return calendarLabels.get(key) ?: DateUtils.formatDateRange(context, timestamp, timestamp, flags).also {
            calendarLabels.put(key, it)
        }
    }

    private fun LocalDateTime.isSameDayAs(other: LocalDateTime): Boolean {
        return date == other.date
    }

    private fun LocalDateTime.isWithinPastSevenDaysOf(other: LocalDateTime): Boolean {
        val daysUntil = date.daysUntil(other.date)
        return daysUntil in 1 until DAYS_PER_WEEK
    }

    private fun LocalDateTime.isSameYearAs(other: LocalDateTime): Boolean {
        return year == other.year
    }

    private companion object {
        private const val DAYS_PER_WEEK = 7

        val isoDateTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT)
    }
}
