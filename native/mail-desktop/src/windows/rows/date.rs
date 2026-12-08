//! Local Windows calendar strings for the inbox and the selected reader.
use crate::calendar::{Day, Label};
use std::ptr;

#[repr(C)]
#[derive(Default)]
struct SystemTime([u16; 8]);

#[repr(C)]
#[derive(Debug, PartialEq)]
struct FileTime {
    low: u32,
    high: u32,
}

fn filetime(ms: i64) -> Option<FileTime> {
    // Win32 accepts UTC FILETIMEs in [0, 2^63), in 100 ns ticks from 1601.
    let ticks = ms.checked_add(11_644_473_600_000)?.checked_mul(10_000)?;
    (ticks >= 0).then_some(FileTime { low: ticks as u32, high: (ticks >> 32) as u32 })
}

#[cfg_attr(windows, link(name = "kernel32"))]
unsafe extern "system" {
    fn GetLocalTime(now: *mut SystemTime);
    fn GetLocaleInfoEx(locale: *const u16, field: u32, buf: *mut u16, capacity: i32) -> i32;
    fn GetTimeFormatEx(locale: *const u16, flags: u32, time: *const SystemTime, picture: *const u16,
        buf: *mut u16, capacity: i32) -> i32;
    fn FileTimeToSystemTime(time: *const FileTime, utc: *mut SystemTime) -> i32;
    fn SystemTimeToTzSpecificLocalTimeEx(
        zone: *const std::ffi::c_void, utc: *const SystemTime, local: *mut SystemTime,
    ) -> i32;
    fn GetDateFormatEx(
        locale: *const u16, flags: u32, time: *const SystemTime, picture: *const u16,
        date: *mut u16, capacity: i32, calendar: *const u16,
    ) -> i32;
}

impl SystemTime {
    fn at(ms: i64) -> Option<Self> {
        let time = filetime(ms)?;
        let (mut utc, mut local) = (Self::default(), Self::default());
        (unsafe { FileTimeToSystemTime(&time, &mut utc) != 0
            && SystemTimeToTzSpecificLocalTimeEx(ptr::null(), &utc, &mut local) != 0 }).then_some(local)
    }
    fn day(&self) -> Option<Day> {
        Day::new(self.0[0].into(), self.0[1].into(), self.0[3].into())
    }
}

pub(in crate::windows) fn local(ms: i64) -> Vec<u16> {
    SystemTime::at(ms).map_or_else(Vec::new, |date| formatted(&date, Label::FullDate, &[]))
}

pub(in crate::windows) fn detail(ms: i64) -> Option<String> {
    let local = SystemTime::at(ms)?;
    let date = windows_text(|buf, cap| unsafe {
        GetDateFormatEx(ptr::null(), 0x42, &local, ptr::null(), buf, cap, ptr::null())
    }); // DATE_AUTOLAYOUT | DATE_LONGDATE
    let time = windows_text(|buf, cap| unsafe {
        GetTimeFormatEx(ptr::null(), 0, &local, ptr::null(), buf, cap)
    });
    if date.is_empty() || time.is_empty() { return None; }
    Some(format!("{} {}", String::from_utf16(&date).ok()?, String::from_utf16(&time).ok()?))
}

pub(in crate::windows) struct Dates { today: Option<Day>, month_day: Vec<u16>, numeric: Vec<u16> }
impl Dates {
    pub(in crate::windows) fn now() -> Self {
        let mut now = SystemTime::default();
        unsafe { GetLocalTime(&mut now) };
        Self::at(&now)
    }
    #[cfg(test)]
    pub(in crate::windows) fn at_millis(ms: i64) -> Self {
        Self::at(&SystemTime::at(ms).unwrap())
    }
    fn at(now: &SystemTime) -> Self {
        let locale = |field| windows_text(|buf, cap| unsafe { GetLocaleInfoEx(ptr::null(), field, buf, cap) });
        // Use the user's short-date order and separator even when a custom short date includes words.
        let numeric = numeric_picture(&locale(0x21), &locale(0x1d)); // LOCALE_IDATE, LOCALE_SDATE
        Self { today: now.day(), month_day: abbreviated(locale(0x78)), numeric }
    }
    pub(super) fn format(&self, ms: i64) -> Vec<u16> {
        let Some(local) = SystemTime::at(ms) else { return Vec::new() };
        let style = self.today.and_then(|now| local.day().map(|day| day.label(now))).unwrap_or(Label::FullDate);
        formatted(&local, style, if style == Label::FullDate { &self.numeric } else { &self.month_day })
    }
}

fn numeric_picture(order: &[u16], separator: &[u16]) -> Vec<u16> {
    let fields = match order {
        [48] => ["M", "d", "yyyy"], // month first
        [49] => ["d", "M", "yyyy"],
        [50] => ["yyyy", "M", "d"],
        _ => return Vec::new(),
    };
    let mut picture = Vec::new();
    for (index, field) in fields.iter().enumerate() {
        if index != 0 && !separator.is_empty() {
            picture.push(39);
            for &unit in separator {
                if unit == 39 { picture.push(39); }
                picture.push(unit);
            }
            picture.push(39);
        }
        picture.extend(field.encode_utf16());
    }
    picture.push(0);
    picture
}

// Modify only unquoted month fields in the native month/day picture.
fn abbreviated(mut pattern: Vec<u16>) -> Vec<u16> {
    let (mut quoted, mut run) = (false, 0);
    pattern.retain(|&c| {
        if c == 39 { quoted = !quoted; }
        if !quoted && c == 77 { run += 1; } else { run = 0; }
        run <= 3
    });
    if !pattern.is_empty() { pattern.push(0); }
    pattern
}

fn formatted(date: &SystemTime, label: Label, picture: &[u16]) -> Vec<u16> {
    const WEEKDAY: &[u16] = &[100, 100, 100, 0]; // ddd
    windows_text(|buffer, cap| unsafe {
        if label == Label::Time {
            return GetTimeFormatEx(ptr::null(), 2, date, ptr::null(), buffer, cap); // TIME_NOSECONDS
        }
        let (flags, picture) = match label {
            Label::Weekday => (0, WEEKDAY.as_ptr()),
            Label::MonthDay | Label::FullDate if !picture.is_empty() => (0, picture.as_ptr()),
            Label::MonthDay => (0xc0, ptr::null()), // DATE_AUTOLAYOUT | DATE_MONTHDAY
            _ => (0x41, ptr::null()), // DATE_AUTOLAYOUT | DATE_SHORTDATE
        };
        GetDateFormatEx(ptr::null(), flags, date, picture, buffer, cap, ptr::null())
    })
}

fn windows_text(format: impl Fn(*mut u16, i32) -> i32) -> Vec<u16> {
    // Most dates fit on the stack. Long customized formats get an exact buffer.
    let mut short = [0; 64];
    let len = format(short.as_mut_ptr(), short.len() as i32);
    if len != 0 {
        return date_slice(&short, len).to_vec();
    }
    let need = format(ptr::null_mut(), 0);
    if need <= short.len() as i32 { return Vec::new() }
    let mut date = vec![0; need as usize];
    let written = format(date.as_mut_ptr(), need);
    let length = date_slice(&date, written).len();
    date.truncate(length);
    date
}

fn date_slice(buf: &[u16], length_with_nul: i32) -> &[u16] {
    match usize::try_from(length_with_nul).ok().and_then(|n| buf.get(..n)) {
        Some([date @ .., 0]) => date,
        _ => &[],
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn epoch_and_negative_timestamps_retain_milliseconds() {
        assert_eq!(filetime(0), Some(FileTime { low: 0xD53E8000, high: 0x019DB1DE }));
        let ticks = |ms| filetime(ms).map(|t| u64::from(t.high) << 32 | u64::from(t.low));
        assert_eq!(ticks(-1), Some(116_444_735_999_990_000));
        assert_eq!(ticks(-11_644_473_600_000), Some(0));
        for invalid in [i64::MIN, -11_644_473_600_001, i64::MAX] {
            assert_eq!(ticks(invalid), None);
        }
    }

    #[test]
    fn native_lengths_drop_terminator_and_reject_failure() {
        let date = [0x200e, 0x0661, 0, 7];
        assert_eq!(date_slice(&date, 3), &date[..2]);
        for length in [0, -1, 2, 5] { assert!(date_slice(&date, length).is_empty()); }
    }

    #[test]
    fn locale_pictures_keep_literal_month_symbols_and_numeric_field_order() {
        let units = |s: &str| s.encode_utf16().collect::<Vec<_>>();
        assert_eq!(abbreviated(units("d 'MMMM' MMMM yyyy")), units("d 'MMMM' MMM yyyy\0"));
        assert_eq!(abbreviated(units("M'月'd'日'")), units("M'月'd'日'\0"));
        assert_eq!(numeric_picture(&units("1"), &units(".")), units("d'.'M'.'yyyy\0"));
        assert_eq!(numeric_picture(&units("2"), &units("/")), units("yyyy'/'M'/'d\0"));
    }

    #[cfg(windows)]
    #[test]
    fn system_formats_local_epoch_and_omits_unrepresentable_date() {
        assert!(!local(-1).is_empty());
        assert!(!local(0).contains(&0));
        assert_ne!(detail(0).unwrap(), detail(60_000).unwrap());
        assert!(detail(i64::MAX).is_none());
        assert!(local(i64::MAX).is_empty());
    }
}
