//! Incoming Date field handling, kept separate from transport receipt metadata.

use super::headers::Headers;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MessageDate<'a> {
    Missing,
    Invalid(&'a [u8]),
    Valid(i64),
}

/// Interpret the first Date field, as the Android message model does. An invalid
/// first value is not replaced by a later Date field or a receipt timestamp.
pub fn message_date(headers: &Headers) -> MessageDate<'_> {
    let Some(field) = headers.first("Date") else {
        return MessageDate::Missing;
    };
    match parse_date_header(field.unfolded_value()) {
        Some(millis) => MessageDate::Valid(millis),
        None => MessageDate::Invalid(field.raw_value()),
    }
}

/// Parse one RFC message Date value to Unix milliseconds. Mirrors the legacy
/// mime4j DateTimeField grammar and calendar rollover, not the strict Maildir
/// date-admission rules. No platform zone or current time is consulted.
pub fn parse_date_header(raw: &[u8]) -> Option<i64> {
    const WEEKDAYS: &[&[u8]] = &[b"Mon", b"Tue", b"Wed", b"Thu", b"Fri", b"Sat", b"Sun"];
    const MONTHS: &[&[u8]] = &[
        b"Jan", b"Feb", b"Mar", b"Apr", b"May", b"Jun",
        b"Jul", b"Aug", b"Sep", b"Oct", b"Nov", b"Dec",
    ];
    let mut input = DateInput(raw);
    input.skip_cfws()?;
    if input.0.first().is_some_and(u8::is_ascii_alphabetic) {
        input.named(WEEKDAYS)?;
        input.require(b',')?;
    }
    let (day, _) = input.digits()?;
    let month = input.named(MONTHS)?;
    let (year, width) = input.digits()?;
    // The MIME grammar expands two-digit years at 70, before DateTime's
    // separate one- and three-digit year normalization.
    let year = i64::from(year) + match width {
        1 => 2000,
        2 if year < 70 => 2000,
        2 | 3 => 1900,
        _ => 0,
    };
    let (hour, _) = input.digits()?;
    input.require(b':')?;
    let (minute, _) = input.digits()?;
    input.skip_cfws()?;
    let second = if input.take(b':') { input.digits()?.0 } else { 0 };
    let offset = input.zone()?;
    input.skip_cfws()?;
    if !input.0.is_empty() {
        return None;
    }

    // GregorianCalendar normalizes out-of-range day/time fields before
    // subtracting the zone offset, and does not compare the stated weekday.
    let time = i64::from(hour) * 3600 + i64::from(minute) * 60 + i64::from(second);
    let day = i64::from(day) + time / 86_400;
    let days = civil_days(year, month, day, false);
    let days = if days < civil_days(1582, 9, 15, false) {
        civil_days(year, month, day, true)
    } else {
        days
    };
    (days * 86_400 + time % 86_400 - i64::from(offset) * 60).checked_mul(1000)
}

fn civil_days(year: i64, month: usize, day: i64, julian: bool) -> i64 {
    const MONTH_START: [i64; 12] = [0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334];
    let prev = year - 1;
    let leap = year.rem_euclid(4) == 0
        && (julian || year.rem_euclid(100) != 0 || year.rem_euclid(400) == 0);
    let days = prev * 365 + prev.div_euclid(4) + MONTH_START[month]
        + i64::from(month > 1 && leap) + day - 1;
    if julian {
        days - 719_164
    } else {
        days - prev.div_euclid(100) + prev.div_euclid(400) - 719_162
    }
}

struct DateInput<'a>(&'a [u8]);

impl DateInput<'_> {
    fn take(&mut self, token: u8) -> bool {
        if self.0.first() == Some(&token) {
            self.0 = &self.0[1..];
            true
        } else {
            false
        }
    }

    fn require(&mut self, token: u8) -> Option<()> {
        self.skip_cfws()?;
        self.take(token).then_some(())
    }

    fn skip_cfws(&mut self) -> Option<()> {
        loop {
            match self.0 {
                [b' ' | b'\t', rest @ ..]
                | [b'\r', b'\n', b' ' | b'\t', rest @ ..]
                | [b'\n', b' ' | b'\t', rest @ ..] => self.0 = rest,
                [b'(', rest @ ..] => {
                    self.0 = rest;
                    let mut depth = 1usize;
                    while depth != 0 {
                        let (&byte, rest) = self.0.split_first()?;
                        self.0 = rest;
                        match byte {
                            b'(' => depth += 1,
                            b')' => depth -= 1,
                            b'\\' => self.0 = self.0.split_first()?.1,
                            _ => {}
                        }
                    }
                }
                _ => return Some(()),
            }
        }
    }

    fn digits(&mut self) -> Option<(i32, usize)> {
        self.skip_cfws()?;
        let width = self.0.iter().take_while(|byte| byte.is_ascii_digit()).count();
        if width == 0 {
            return None;
        }
        let value = self.0[..width].iter().try_fold(0i32, |n, &digit| {
            n.checked_mul(10)?.checked_add(i32::from(digit - b'0'))
        })?;
        self.0 = &self.0[width..];
        Some((value, width))
    }

    fn named(&mut self, names: &[&[u8]]) -> Option<usize> {
        self.skip_cfws()?;
        for (i, &name) in names.iter().enumerate() {
            if self.0.get(..name.len()).is_some_and(|s| s.eq_ignore_ascii_case(name)) {
                self.0 = &self.0[name.len()..];
                return Some(i);
            }
        }
        None
    }

    fn zone(&mut self) -> Option<i32> {
        self.skip_cfws()?;
        let sign = if self.take(b'+') {
            1i32
        } else if self.take(b'-') {
            -1
        } else {
            const ZONES: &[&[u8]] = &[b"UT", b"GMT", b"EST", b"EDT", b"CST", b"CDT", b"MST", b"MDT", b"PST", b"PDT"];
            const HOURS: [i32; 10] = [0, 0, -5, -4, -6, -5, -7, -6, -8, -7];
            if let Some(i) = self.named(ZONES) {
                return Some(HOURS[i] * 60);
            }
            // Mime4j follows RFC 5322 in treating obsolete military zones as
            // unknown offsets (like -0000), except J which is not a zone.
            let (&letter, rest) = self.0.split_first()?;
            if letter.is_ascii_alphabetic() && !letter.eq_ignore_ascii_case(&b'J') {
                self.0 = rest;
                return Some(0);
            }
            return None;
        };
        let (value, _) = self.digits()?;
        Some(sign * (value / 100 * 60 + value % 100))
    }
}
