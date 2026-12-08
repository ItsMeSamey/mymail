//! Gregorian civil days shared by mail timestamps and the contextual inbox label.
#[derive(Copy, Clone)]
pub(crate) struct Day { year: i64, pub(crate) serial: i64 }

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub(crate) enum Label { Time, Weekday, MonthDay, FullDate }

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
