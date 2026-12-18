//! Local Windows calendar strings for the inbox and the selected reader.
use crate::calendar::{iso_local, Day, InboxDateFormat, Label};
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

pub(in crate::windows) struct Dates {
    today: Option<Day>, month_day: Vec<u16>, numeric: Vec<u16>,
    #[cfg(windows)]
    full: Option<Option<crate::windows::quote_date::Full>>, // not requested / system unavailable / ready
}

fn locale_info(field: u32) -> Vec<u16> {
    windows_text(|buf, cap| unsafe { GetLocaleInfoEx(ptr::null(), field, buf, cap) })
}
impl Dates {
    pub(in crate::windows) fn reader_date(&mut self, ms: i64) -> Vec<u16> {
        self.format(ms, InboxDateFormat::Contextual)
    }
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
        // Use the user's short-date order and separator even when a custom short date includes words.
        let numeric = numeric_picture(&locale_info(0x21), &locale_info(0x1d)); // LOCALE_IDATE, LOCALE_SDATE
        Self { today: now.day(), month_day: abbreviated(locale_info(0x78)), numeric,
            #[cfg(windows)] full: Default::default() }
    }
    fn format(&mut self, ms: i64, mode: InboxDateFormat) -> Vec<u16> {
        let mut text = Vec::new();
        self.append(ms, mode, &mut text);
        text
    }

    // Append one complete label or nothing. The preceding rows share this buffer.
    pub(super) fn append(&mut self, ms: i64, mode: InboxDateFormat, out: &mut Vec<u16>) {
        let Some(local) = SystemTime::at(ms) else { return };
        let style = mode.style(local.day(), self.today);
        match style {
            Label::IsoDateTime => {
                let [y, m, _, d, h, min, _, _] = local.0;
                // SYSTEMTIME fields come from the host's local-zone conversion.
                if let Some(text) = iso_local(i64::from(y), m as u8, d as u8, h as u8, min as u8) {
                    out.extend(text.encode_utf16());
                }
            }
            Label::FullDateTime => {
                #[cfg(windows)]
                if let Some(full) = self.full.get_or_insert_with(|| {
                    let tag = String::from_utf16(&locale_info(0x5c)).ok()?; // LOCALE_SNAME
                    let locale = std::ffi::CString::new(tag).ok()?;
                    let clock = match locale_info(0x23).as_slice() { // LOCALE_ITIME
                        [48] => Some(false), [49] => Some(true), _ => None,
                    };
                    crate::windows::quote_date::Full::new(&locale, clock)
                }).as_mut() {
                    if full.append(ms, out).is_some() { return; }
                }
                // Without usable system ICU keep the original numeric fields and
                // user clock. Separator/order of the two parts is then not CLDR.
                const ISO_DATE: &[u16] = &[121,121,121,121,45,77,77,45,100,100,0];
                let picture = if self.numeric.is_empty() { ISO_DATE } else { &self.numeric };
                let start = out.len();
                formatted(&local, Label::FullDate, picture, out);
                if out.len() == start { return; }
                out.push(32);
                let time = out.len();
                formatted(&local, Label::Time, &[], out);
                if out.len() == time { out.truncate(start); }
            }
            _ => formatted(&local, style, if style == Label::FullDate { &self.numeric } else { &self.month_day }, out),
        }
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

fn formatted(date: &SystemTime, label: Label, picture: &[u16], out: &mut Vec<u16>) {
    const WEEKDAY: &[u16] = &[100, 100, 100, 0]; // ddd
    append_windows_text(out, |buffer, cap| unsafe {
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
    let mut out = Vec::new();
    append_windows_text(&mut out, format);
    out
}

fn append_windows_text(out: &mut Vec<u16>, format: impl Fn(*mut u16, i32) -> i32) {
    // Most dates fit on the stack. Long customized formats get an exact buffer.
    let mut short = [0; 64];
    let len = format(short.as_mut_ptr(), short.len() as i32);
    if len != 0 {
        out.extend_from_slice(date_slice(&short, len));
        return;
    }
    let need = format(ptr::null_mut(), 0);
    if need <= short.len() as i32 { return; }
    let mut date = vec![0; need as usize];
    let written = format(date.as_mut_ptr(), need);
    out.extend_from_slice(date_slice(&date, written));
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
    fn native_labels_append_without_terminators_or_partial_failed_retries() {
        let mut packed = vec![0x200f];
        for n in [3, 63, 64, 91] {
            let start = packed.len();
            append_windows_text(&mut packed, |buf, cap| {
                if cap == 0 { return n + 1; }
                if cap <= n { return 0; }
                let slice = unsafe { std::slice::from_raw_parts_mut(buf, cap as usize) };
                slice[..n as usize].fill(0x0663);
                slice[n as usize] = 0;
                n + 1
            });
            assert_eq!(&packed[start..], vec![0x0663; n as usize].as_slice());
        }
        let before = packed.clone();
        for written in [-1, 0, 66] {
            append_windows_text(&mut packed, |_, cap| match cap { 0 => 65, 64 => 0, _ => written });
            assert_eq!(packed, before);
        }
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
    fn inbox_full_and_iso_keep_the_local_minute_not_seconds_or_relative_buckets() {
        use InboxDateFormat::{Contextual, Full, Iso};
        let ms = 1_600_545_600_000;
        let mut dates = Dates::at_millis(ms);
        let local = SystemTime::at(ms).unwrap().0;
        let expected = format!("{:04}-{:02}-{:02} {:02}:{:02}", local[0], local[1], local[3], local[4], local[5]);
        assert_eq!(String::from_utf16(&dates.format(ms, Iso)).unwrap(), expected);
        for mode in [Full, Iso] {
            let value = dates.format(ms, mode);
            assert!(!value.is_empty() && value != dates.format(ms, Contextual));
            assert_eq!(value, dates.format(ms + 1_000, mode));
            assert_ne!(value, dates.format(ms + 60_000, mode));
            assert!(dates.format(i64::MAX, mode).is_empty());
        }
    }

    #[cfg(windows)]
    #[test]
    fn system_formats_local_epoch_and_omits_unrepresentable_date() {
        let mut dates = Dates::now();
        assert!(!dates.reader_date(-1).is_empty());
        assert!(!dates.reader_date(0).contains(&0));
        assert_ne!(detail(0).unwrap(), detail(60_000).unwrap());
        assert!(detail(i64::MAX).is_none());
        assert!(dates.reader_date(i64::MAX).is_empty());
    }
}
