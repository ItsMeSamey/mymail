package app.smallthings.email.core.ui.nativeui.common.date

import android.content.Context
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale
import kotlinx.datetime.format.DayOfWeekNames
import kotlinx.datetime.format.MonthNames

/** Date names supplied explicitly to native date/time renderers. */
data class DateTimeConfiguration(
    val monthNames: MonthNames = MonthNames.ENGLISH_ABBREVIATED,
    val dayOfWeekNames: DayOfWeekNames = DayOfWeekNames.ENGLISH_ABBREVIATED,
)

/** Uses the app's selected resource locale, with ISO Monday-first weekday ordering. */
fun Context.dateTimeConfiguration(): DateTimeConfiguration {
    val locales = resources.configuration.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    val symbols = DateFormatSymbols(locale)
    val weekdayIndices = listOf(
        Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY,
        Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY,
    )
    return DateTimeConfiguration(
        monthNames = MonthNames(symbols.shortMonths.take(12)),
        dayOfWeekNames = DayOfWeekNames(weekdayIndices.map { symbols.shortWeekdays[it] }),
    )
}
