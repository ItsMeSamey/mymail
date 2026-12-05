//! Short date in the user's Windows calendar and time zone; calculated once per row.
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
    fn FileTimeToSystemTime(time: *const FileTime, utc: *mut SystemTime) -> i32;
    fn SystemTimeToTzSpecificLocalTimeEx(
        zone: *const std::ffi::c_void, utc: *const SystemTime, local: *mut SystemTime,
    ) -> i32;
    fn GetDateFormatEx(
        locale: *const u16, flags: u32, time: *const SystemTime, picture: *const u16,
        date: *mut u16, capacity: i32, calendar: *const u16,
    ) -> i32;
}

pub(super) fn local(ms: i64) -> Vec<u16> {
    let Some(time) = filetime(ms) else { return Vec::new() };
    let (mut utc, mut local) = (SystemTime::default(), SystemTime::default());
    if unsafe { FileTimeToSystemTime(&time, &mut utc) } == 0
        || unsafe { SystemTimeToTzSpecificLocalTimeEx(ptr::null(), &utc, &mut local) } == 0
    {
        return Vec::new();
    }
    let format = |buffer: *mut u16, capacity: i32| unsafe {
        // DATE_SHORTDATE | DATE_AUTOLAYOUT; null locale honors the user's overrides.
        GetDateFormatEx(ptr::null(), 0x41, &local, ptr::null(), buffer, capacity, ptr::null())
    };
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

    #[cfg(windows)]
    #[test]
    fn system_formats_local_epoch_and_omits_unrepresentable_date() {
        assert!(!local(-1).is_empty());
        assert!(!local(0).contains(&0));
        assert!(local(i64::MAX).is_empty());
    }
}
