//! Original message Date and IMAP INTERNALDATE, independent of locale and system clock.
const MAX_HEADER: usize = 64 * 1024;
const MAX_DATE: usize = 512;
const MONTHS: &[u8] = b"JanFebMarAprMayJunJulAugSepOctNovDec";
const WEEKDAYS: &[u8] = b"SunMonTueWedThuFriSat";

fn named(s: &[u8], names: &[u8]) -> Option<usize> {
    names
        .chunks_exact(3)
        .position(|n| n.eq_ignore_ascii_case(s))
}
fn digits(s: &[u8], min: usize, max: usize) -> Option<i64> {
    ((min..=max).contains(&s.len()) && s.iter().all(u8::is_ascii_digit))
        .then(|| s.iter().fold(0i64, |n, &b| n * 10 + i64::from(b - b'0')))
}
fn offset(s: &[u8]) -> Option<i64> {
    let [sign @ (b'+' | b'-'), h1, h2, m1, m2] = *s else {
        return None;
    };
    let h = digits(&[h1, h2], 2, 2)?;
    let m = digits(&[m1, m2], 2, 2)?;
    (h < 24 && m < 60).then_some((if sign == b'-' { -1 } else { 1 }) * (h * 60 + m))
}
fn header_offset(s: &[u8]) -> Option<i64> {
    if matches!(s.first(), Some(b'+' | b'-')) {
        return offset(s);
    }
    // Only obsolete names with an unambiguous offset (RFC 5322 section 4.3).
    for (zone, hours) in [
        (&b"UT"[..], 0),
        (b"GMT", 0),
        (b"EST", -5),
        (b"EDT", -4),
        (b"CST", -6),
        (b"CDT", -5),
        (b"MST", -7),
        (b"MDT", -6),
        (b"PST", -8),
        (b"PDT", -7),
    ] {
        if s.eq_ignore_ascii_case(zone) {
            return Some(hours * 60);
        }
    }
    None
}
fn epoch_ms(
    year: i64,
    month: usize,
    day: i64,
    time: &[u8],
    zone: i64,
    weekday: Option<usize>,
) -> Option<i64> {
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    const START: [i64; 13] = [0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334, 365];
    let month_len = START[month + 1] - START[month] + i64::from(month == 1 && leap);
    if year == 0 || !(1..=month_len).contains(&day) {
        return None;
    }
    let y = year - 1;
    // In the proleptic Gregorian calendar 719162 days precede 1970-01-01.
    let days = y * 365 + y / 4 - y / 100 + y / 400 - 719_162
        + START[month]
        + i64::from(month > 1 && leap)
        + day
        - 1;
    if weekday.is_some_and(|w| w as i64 != (days + 4).rem_euclid(7)) {
        return None;
    }
    let mut parts = time.split(|&c| c == b':');
    let h = digits(parts.next()?, 2, 2)?;
    let m = digits(parts.next()?, 2, 2)?;
    let s = match parts.next() {
        Some(s) => digits(s, 2, 2)?,
        None => 0,
    };
    if h >= 24 || m >= 60 || s > 60 || parts.next().is_some() {
        return None;
    }
    let minutes = (days * 24 + h) * 60 + m - zone;
    // POSIX has no leap-second slot; normalize an end-of-UTC-day leap second.
    if s == 60 && minutes.rem_euclid(1440) != 1439 {
        return None;
    }
    Some((minutes * 60 + s) * 1000)
}
pub(super) fn internal_date_ms(s: &[u8]) -> Option<i64> {
    if s.len() != 26 || s[2] != b'-' || s[6] != b'-' || s[11] != b' ' || s[20] != b' ' {
        return None;
    }
    let day = s[..2].strip_prefix(b" ").unwrap_or(&s[..2]);
    epoch_ms(
        digits(&s[7..11], 4, 4)?,
        named(&s[3..6], MONTHS)?,
        digits(day, 1, 2)?,
        &s[12..20],
        offset(&s[21..])?,
        None,
    )
}

// Ignore comments and unfold whitespace in a single bounded scratch buffer.
// Reject malformed comments rather than reinterpret their contents as date fields.
fn header_value(raw: &[u8]) -> Option<i64> {
    if raw.len() > MAX_DATE {
        return None;
    }
    let mut buf = [0; MAX_DATE];
    let (mut n, mut depth, mut escape) = (0, 0, false);
    for (i, &b) in raw.iter().enumerate() {
        if (b.is_ascii_control() && !matches!(b, b'\t' | b'\r' | b'\n'))
            || (b == b'\r' && raw.get(i + 1) != Some(&b'\n'))
        {
            return None;
        }
        if escape {
            escape = false;
            continue;
        }
        match b {
            b'(' => {
                if depth == 0 {
                    buf[n] = b' ';
                    n += 1;
                }
                depth += 1;
            }
            b')' if depth > 0 => depth -= 1,
            b'\\' if depth > 0 => escape = true,
            _ if depth > 0 => (),
            _ => {
                buf[n] = b;
                n += 1;
            }
        }
    }
    if depth != 0 {
        return None;
    }
    let s = std::str::from_utf8(&buf[..n]).ok()?;
    let (weekday, s) = match s.split_once(',') {
        Some((w, rest)) => (Some(named(w.trim_ascii().as_bytes(), WEEKDAYS)?), rest),
        None => (None, s),
    };
    let mut words = s.split_ascii_whitespace().map(str::as_bytes);
    let d = digits(words.next()?, 1, 2)?;
    let m = named(words.next()?, MONTHS)?;
    let raw_year = words.next()?;
    let y = digits(raw_year, 2, 4)?;
    let y = match raw_year.len() {
        2 if y < 50 => y + 2000,
        2 | 3 => y + 1900,
        _ if y >= 1900 => y,
        _ => return None,
    };
    let t = words.next()?;
    let z = header_offset(words.next()?)?;
    if words.next().is_some() {
        return None;
    }
    epoch_ms(y, m, d, t, z, weekday)
}

/// Require a complete, bounded top-level header; never scan MIME parts or body
/// text. Duplicate dates are ambiguous even when one looks valid.
pub(super) fn header_date_ms(raw: &[u8]) -> Option<i64> {
    let header = &raw[..raw.len().min(MAX_HEADER)];
    let mut pos = 0;
    let mut date = None;
    let mut continuing = false;
    loop {
        let lf = pos + header[pos..].iter().position(|&b| b == b'\n')?;
        let line = header[pos..lf]
            .strip_suffix(b"\r")
            .unwrap_or(&header[pos..lf]);
        if line.is_empty() {
            let (start, end) = date?;
            return header_value(&header[start..end]);
        }
        if matches!(line[0], b' ' | b'\t') {
            if continuing {
                date.as_mut()?.1 = pos + line.len();
            }
        } else {
            let colon = line.iter().position(|&b| b == b':')?;
            let name = &line[..colon];
            continuing = name
                .get(..4)
                .is_some_and(|n| n.eq_ignore_ascii_case(b"Date"))
                && name[4..].iter().all(|c| matches!(c, b' ' | b'\t'));
            if continuing {
                if date.is_some() {
                    return None;
                }
                date = Some((pos + colon + 1, pos + line.len()));
            }
        }
        pos = lf + 1;
    }
}

#[cfg(test)]
#[path = "message_date_tests.rs"]
mod tests;
