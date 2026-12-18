//! Gregorian civil days shared by mail timestamps and the contextual inbox label.
#[derive(Copy, Clone)]
pub(crate) struct Day { year: i64, pub(crate) serial: i64 }

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub(crate) enum Label { Time, Weekday, MonthDay, FullDate, FullDateTime, IsoDateTime }

/// Stock Inbox choices in the order of message_list_date_time_format_values.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub(crate) enum InboxDateFormat { #[default] Contextual, Full, Iso }

impl InboxDateFormat {
    pub(crate) const ALL: [Self; 3] = [Self::Contextual, Self::Full, Self::Iso];
    pub(crate) fn from_index(index: u8) -> Option<Self> { Self::ALL.get(usize::from(index)).copied() }
    pub(crate) const fn index(self) -> u8 { self as u8 }

    pub(crate) fn style(self, date: Option<Day>, today: Option<Day>) -> Label {
        match self {
            Self::Contextual => date.zip(today).map_or(Label::FullDate, |(d, now)| d.label(now)),
            Self::Full => Label::FullDateTime,
            Self::Iso => Label::IsoDateTime,
        }
    }
}

/// Mail's Locale.ROOT "uuuu-MM-dd HH:mm", not an ISO instant. Only the host
/// converts the original timestamp to local Gregorian fields; no UTC fallback.
pub(crate) fn iso_local(year: i64, month: u8, day: u8, hour: u8, minute: u8) -> Option<String> {
    Day::new(year, usize::from(month), i64::from(day))?;
    if hour > 23 || minute > 59 { return None; }
    let sign = if year > 9999 { "+" } else { "" };
    Some(format!("{sign}{year:04}-{month:02}-{day:02} {hour:02}:{minute:02}"))
}

impl Day {
    pub(crate) fn new(year: i64, month: usize, day: i64) -> Option<Self> {
        const START: [i64; 13] = [0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334, 365];
        if !(1..=65_535).contains(&year) || !(1..=12).contains(&month) { return None; }
        let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
        let length = START[month] - START[month - 1] + i64::from(month == 2 && leap);
        if !(1..=length).contains(&day) { return None; }
        let y = year - 1;
        // 719162 civil days precede 1970-01-01.
        let serial = y * 365 + y / 4 - y / 100 + y / 400 - 719_162
            + START[month - 1] + i64::from(month > 2 && leap) + day - 1;
        Some(Self { year, serial })
    }

    pub(crate) fn label(self, today: Self) -> Label {
        match today.serial - self.serial {
            0 => Label::Time,
            1..=6 => Label::Weekday,
            _ if self.year == today.year => Label::MonthDay,
            _ => Label::FullDate,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stock_inbox_choices_keep_local_context_distinct_from_full_and_iso() {
        use InboxDateFormat::{Contextual, Full, Iso};
        let day = Day::new(2024, 3, 10);
        assert_eq!(InboxDateFormat::default(), Contextual);
        for (i, (mode, expected)) in [(Contextual, Label::Time), (Full, Label::FullDateTime), (Iso, Label::IsoDateTime)]
            .into_iter().enumerate() {
            assert_eq!(InboxDateFormat::from_index(i as u8), Some(mode));
            assert_eq!(usize::from(mode.index()), i);
            assert_eq!(mode.style(day, day), expected);
            if mode != Contextual { assert_eq!(mode.style(day, None), expected); }
        }
        assert_eq!(Contextual.style(day, None), Label::FullDate);
        assert_eq!(InboxDateFormat::from_index(3), None);
        assert_eq!(InboxDateFormat::from_index(255), None);
    }

    #[test]
    fn iso_outputs_the_local_minute_with_root_digits_not_an_offset_or_seconds() {
        for (y, m, d, h, min, expected) in [
            (1969, 12, 31, 23, 59, "1969-12-31 23:59"),
            (2024, 2, 29, 0, 5, "2024-02-29 00:05"),
            (9, 1, 3, 7, 2, "0009-01-03 07:02"),
            (10000, 1, 1, 0, 0, "+10000-01-01 00:00"),
        ] {
            assert_eq!(iso_local(y, m, d, h, min).as_deref(), Some(expected));
        }
        for (m, d, h, min) in [(0, 1, 0, 0), (2, 30, 0, 0), (1, 1, 24, 0), (1, 1, 0, 60)] {
            assert!(iso_local(2024, m, d, h, min).is_none());
        }
    }

    #[test]
    fn local_days_cross_new_year_and_leap_day_before_year_formatting() {
        let day = |y, m, d| Day::new(y, m, d).unwrap();
        let now = day(2024, 1, 4);
        for (date, expected) in [
            (now, Label::Time), (day(2023, 12, 29), Label::Weekday),
            (day(2023, 12, 28), Label::FullDate), (day(2024, 1, 5), Label::MonthDay),
            (day(2025, 1, 1), Label::FullDate),
        ] { assert_eq!(date.label(now), expected); }
        assert_eq!(day(2024, 2, 24).label(day(2024, 3, 1)), Label::Weekday);
        assert_eq!(day(2024, 2, 23).label(day(2024, 3, 1)), Label::MonthDay);
        assert!(Day::new(1900, 2, 29).is_none());
    }
}
