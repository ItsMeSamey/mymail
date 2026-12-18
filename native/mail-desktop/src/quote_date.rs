//! The original sent instant in Android's quoted-reply attribution uses a
//! LONG date and LONG time in the default locale and local time zone. The Inbox
//! instead uses a page-scoped numeric date and short clock in the chosen zone.
use std::ffi::{c_char, c_void, CStr};
use std::ptr::{self, NonNull};

const UDAT_LONG: i32 = 1;
const U_BUFFER_OVERFLOW_ERROR: i32 = 15;

#[derive(Clone, Copy)]
pub(crate) struct Api {
    pub(crate) open: unsafe extern "C" fn(i32, i32, *const c_char, *const u16, i32, *const u16, i32, *mut i32) -> *mut c_void,
    pub(crate) format: Format,
    pub(crate) close: Close,
}

type Close = unsafe extern "C" fn(*mut c_void);
type Format = unsafe extern "C" fn(*const c_void, f64, *mut u16, i32, *mut c_void, *mut i32) -> i32;
struct Handle(NonNull<c_void>, Close);

impl Handle {
    fn checked(raw: *mut c_void, close: Close, status: i32) -> Option<Self> {
        let handle = Handle(NonNull::new(raw)?, close);
        // Non-null handles must be closed even on ICU errors. Warnings are successes.
        (status <= 0).then_some(handle)
    }
}
impl Drop for Handle {
    fn drop(&mut self) { unsafe { (self.1)(self.0.as_ptr()) } }
}

fn exact_ms(ms: i64) -> Option<f64> {
    const LIMIT: i64 = 1 << 53;
    (-LIMIT..=LIMIT).contains(&ms).then_some(ms as f64)
}

// ICU returns UTF-16 lengths in code units, without its optional terminator.
fn with_units<T>(mut write: impl FnMut(&mut [u16], &mut i32) -> i32, read: impl FnOnce(&[u16]) -> Option<T>) -> Option<T> {
    let mut status = 0;
    let mut stack = [0u16; 128];
    let mut n = write(&mut stack, &mut status);
    let mut large;
    let buf = if status == U_BUFFER_OVERFLOW_ERROR {
        if !(stack.len() as i32..=4096).contains(&n) { return None; }
        large = vec![0u16; n as usize + 1];
        status = 0;
        n = write(&mut large, &mut status);
        &large[..]
    } else { &stack[..] };
    if status > 0 || n <= 0 { return None; }
    let units = buf.get(..n as usize)?;
    if units.contains(&0) { return None; }
    read(units)
}

fn formatted<T>(handle: &Handle, format: Format, ms: f64, read: impl FnOnce(&[u16]) -> Option<T>) -> Option<T> {
    with_units(|buf, status| unsafe {
        format(handle.0.as_ptr(), ms, buf.as_mut_ptr(), buf.len() as i32, ptr::null_mut(), status)
    }, read)
}

#[derive(Clone, Copy)]
pub(crate) struct PatternApi {
    pub(crate) open: unsafe extern "C" fn(*const c_char, *mut i32) -> *mut c_void,
    pub(crate) best: unsafe extern "C" fn(*mut c_void, *const u16, i32, *mut u16, i32, *mut i32) -> i32,
    pub(crate) close: Close,
    pub(crate) canonical_zone: unsafe extern "C" fn(*const u16, i32, *mut u16, i32, *mut i8, *mut i32) -> i32,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum HourCycle { Locale, H12, H24 }

/// One page's Full timestamps share the regional format, explicit zone and clock
/// choice. The platform creates a new snapshot when those settings change.
pub(crate) struct FullDate<L> {
    handle: Handle,
    format: Format,
    // Fields drop in declaration order: unload the library only after udat_close.
    _library: L,
}

impl<L> FullDate<L> {
    #[cfg(any(not(windows), test))]
    pub(crate) fn format(&mut self, ms: i64) -> Option<String> {
        formatted(&self.handle, self.format, exact_ms(ms)?, |units| String::from_utf16(units).ok())
    }

    /// Windows consumes ICU's original UTF-16. Reject malformed output before
    /// touching the row buffer, just as the UTF-8 conversion does on Linux.
    #[cfg(any(windows, test))]
    pub(crate) fn append_utf16(&mut self, ms: i64, out: &mut Vec<u16>) -> Option<()> {
        formatted(&self.handle, self.format, exact_ms(ms)?, |units| {
            if char::decode_utf16(units.iter().copied()).any(|c| c.is_err()) { return None; }
            out.extend_from_slice(units);
            Some(())
        })
    }
}

impl Api {
    /// # Safety
    /// All three pointers must be functions of the same live ICU library.
    pub(crate) unsafe fn long_local(&self, ms: i64) -> Option<String> {
        let ms = exact_ms(ms)?;
        let mut status = 0;
        let raw = (self.open)(UDAT_LONG, UDAT_LONG, ptr::null(), ptr::null(), 0, ptr::null(), 0, &mut status);
        let handle = Handle::checked(raw, self.close, status)?;
        formatted(&handle, self.format, ms, |units| String::from_utf16(units).ok())
    }

    /// # Safety
    /// Both tables must refer to this same ICU. `library` must keep all its
    /// entry points loaded until dropped. A permanently linked ICU can pass ().
    pub(crate) unsafe fn inbox_full<L>(&self, patterns: PatternApi, locale: &CStr, zone: &[u16],
        cycle: HourCycle, library: L) -> Option<FullDate<L>> {
        if locale.to_bytes().is_empty() || zone.is_empty() || zone.len() > 4096 || zone.contains(&0) {
            return None;
        }
        // ICU's date opener silently substitutes GMT for unrecognized IDs. Its
        // calendar API rejects unknown IDs, while accepting valid custom offsets.
        let zone = with_units(|buf, status| {
            let mut system_id = 0;
            (patterns.canonical_zone)(zone.as_ptr(), zone.len() as i32, buf.as_mut_ptr(), buf.len() as i32,
                &mut system_id, status)
        }, |id| {
            if id.iter().copied().eq("Etc/Unknown".encode_utf16()) { return None; }
            Some(id.to_vec())
        })?;
        let hour = match cycle { HourCycle::Locale => b'j', HourCycle::H12 => b'h', HourCycle::H24 => b'H' };
        let skeleton = [b'y', b'M', b'd', hour, b'm'].map(u16::from);
        let handle = {
            let mut status = 0;
            let raw = (patterns.open)(locale.as_ptr(), &mut status);
            let generator = Handle::checked(raw, patterns.close, status)?;
            with_units(|buf, status| {
                (patterns.best)(generator.0.as_ptr(), skeleton.as_ptr(), skeleton.len() as i32, buf.as_mut_ptr(),
                    buf.len() as i32, status)
            }, |pattern| {
                const UDAT_PATTERN: i32 = -2;
                let mut status = 0;
                let raw = (self.open)(UDAT_PATTERN, UDAT_PATTERN, locale.as_ptr(), zone.as_ptr(), zone.len() as i32,
                    pattern.as_ptr(), pattern.len() as i32, &mut status);
                Handle::checked(raw, self.close, status)
            })?
        };
        Some(FullDate { handle, format: self.format, _library: library })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    thread_local! { static CLOSES: Cell<usize> = const { Cell::new(0) }; }
    unsafe extern "C" fn open(time: i32, date: i32, locale: *const c_char, zone: *const u16,
        zone_len: i32, pattern: *const u16, pattern_len: i32, status: *mut i32) -> *mut c_void {
        if (time, date, zone_len, pattern_len, *status) != (1, 1, 0, 0, 0)
            || !locale.is_null() || !zone.is_null() || !pattern.is_null() { return ptr::null_mut(); }
        *status = -127; // U_USING_DEFAULT_WARNING
        Box::into_raw(Box::new(0u8)).cast()
    }
    unsafe extern "C" fn close(handle: *mut c_void) {
        drop(Box::from_raw(handle.cast::<u8>()));
        CLOSES.with(|n| n.set(n.get() + 1));
    }
    unsafe extern "C" fn format(handle: *const c_void, ms: f64, buf: *mut u16, cap: i32,
        pos: *mut c_void, status: *mut i32) -> i32 {
        if handle.is_null() || !pos.is_null() || *status != 0 { return -1; }
        match ms as i64 {
            -1_234_567_890_123 => {
                // Count is in UTF-16 code units, not bytes or Unicode scalars.
                let units = [0x0663, 0xd83d, 0xdcc5];
                if cap < 3 { return -1; }
                ptr::copy_nonoverlapping(units.as_ptr(), buf, 3);
                *status = -124; // U_STRING_NOT_TERMINATED_WARNING
                3
            }
            0 if cap <= 180 => { *status = U_BUFFER_OVERFLOW_ERROR; 180 }
            0 => { std::slice::from_raw_parts_mut(buf, 180).fill(0x03b1); 180 }
            1 => { *status = 1; 4 }
            2 => { *buf = 0xd800; 1 }
            3 => cap + 1,
            4 => { *status = U_BUFFER_OVERFLOW_ERROR; i32::MAX }
            _ => 0,
        }
    }
    const API: Api = Api { open, format, close };

    #[test]
    fn exact_milliseconds_local_long_styles_unicode_and_bounded_retry() {
        CLOSES.with(|n| n.set(0));
        assert_eq!(unsafe { API.long_local(-1_234_567_890_123) }.as_deref(), Some("٣📅"));
        assert_eq!(unsafe { API.long_local(0) }, Some("α".repeat(180)));
        assert_eq!(CLOSES.with(Cell::get), 2);
    }

    #[test]
    fn failed_malformed_or_empty_results_omit_the_date_and_release_its_formatter() {
        CLOSES.with(|n| n.set(0));
        for ms in 1..=5 { assert!(unsafe { API.long_local(ms) }.is_none()); }
        for ms in [i64::MIN, i64::MAX] { assert!(unsafe { API.long_local(ms) }.is_none()); }
        assert_eq!(CLOSES.with(Cell::get), 5);
    }

    #[test]
    fn open_failure_closes_only_an_acquired_handle() {
        unsafe extern "C" fn failed<const ACQUIRED: bool>(_: i32, _: i32, _: *const c_char,
            _: *const u16, _: i32, _: *const u16, _: i32, status: *mut i32) -> *mut c_void {
            if !ACQUIRED { return ptr::null_mut(); }
            *status = 1;
            Box::into_raw(Box::new(0u8)).cast()
        }
        CLOSES.with(|n| n.set(0));
        for api in [Api { open: failed::<false>, ..API }, Api { open: failed::<true>, ..API }] {
            assert!(unsafe { api.long_local(0) }.is_none());
        }
        assert_eq!(CLOSES.with(Cell::get), 1);
    }

    // Record acquisition and teardown independently of the quote-path tests.
    thread_local! { static EVENTS: std::cell::RefCell<Vec<&'static str>> = const {
        std::cell::RefCell::new(Vec::new())
    }; }
    fn note(s: &'static str) { EVENTS.with(|v| v.borrow_mut().push(s)); }
    fn take() -> Vec<&'static str> { EVENTS.with(|v| std::mem::take(&mut *v.borrow_mut())) }

    struct Library;
    impl Drop for Library { fn drop(&mut self) { note("unload"); } }

    unsafe extern "C" fn canonical_zone(id: *const u16, len: i32, dst: *mut u16, cap: i32,
        system: *mut i8, status: *mut i32) -> i32 {
        let id = std::slice::from_raw_parts(id, len as usize);
        if id.iter().copied().eq("invalid".encode_utf16()) { *status = 1; return 0; }
        if len > cap { *status = U_BUFFER_OVERFLOW_ERROR; return len; }
        ptr::copy_nonoverlapping(id.as_ptr(), dst, id.len());
        *system = 1;
        len
    }
    unsafe extern "C" fn generator(locale: *const c_char, _: *mut i32) -> *mut c_void {
        if CStr::from_ptr(locale) != c"fr_CA" { return ptr::null_mut(); }
        note("generator");
        Box::into_raw(Box::new(0u8)).cast()
    }
    unsafe extern "C" fn best(_: *mut c_void, skeleton: *const u16, len: i32, dst: *mut u16,
        cap: i32, _: *mut i32) -> i32 {
        let s = std::slice::from_raw_parts(skeleton, len as usize);
        if cap < 1 { return 0; }
        note(match String::from_utf16_lossy(s).as_str() {
            "yMdhm" => "12h", "yMdHm" => "24h", "yMdjm" => "locale", _ => return 0,
        });
        *dst = b'y'.into(); // Distinct from the incoming skeleton.
        1
    }
    unsafe extern "C" fn patterned(time: i32, date: i32, locale: *const c_char, zone: *const u16,
        zone_len: i32, pattern: *const u16, pattern_len: i32, _: *mut i32) -> *mut c_void {
        if (time, date, pattern_len) != (-2, -2, 1) || CStr::from_ptr(locale) != c"fr_CA" ||
            *pattern != u16::from(b'y') || !std::slice::from_raw_parts(zone, zone_len as usize)
                .iter().copied().eq("Asia/Kathmandu".encode_utf16()) { return ptr::null_mut(); }
        note("formatter");
        Box::into_raw(Box::new(0u8)).cast()
    }
    unsafe extern "C" fn release_generator(p: *mut c_void) { close(p); note("close generator"); }
    unsafe extern "C" fn release_formatter(p: *mut c_void) { close(p); note("close formatter"); }
    const PATTERNS: PatternApi = PatternApi { open: generator, best, close: release_generator, canonical_zone };
    const PAGE: Api = Api { open: patterned, close: release_formatter, ..API };

    #[test]
    fn full_uses_local_zone_and_requested_cycle_reuses_formatter_then_unloads() {
        let zone: Vec<_> = "Asia/Kathmandu".encode_utf16().collect();
        for (cycle, expected) in [(HourCycle::Locale, "locale"), (HourCycle::H12, "12h"), (HourCycle::H24, "24h")] {
            let mut page = unsafe { PAGE.inbox_full(PATTERNS, c"fr_CA", &zone, cycle, Library) }.unwrap();
            assert_eq!(take(), ["generator", expected, "formatter", "close generator"]);
            assert_eq!(page.format(-1_234_567_890_123).as_deref(), Some("٣📅"));
            assert_eq!(page.format(0), Some("α".repeat(180)));
            assert_eq!(page.format(2), None);
            assert_eq!(page.format(i64::MIN), None);
            let mut packed = vec![0x200f];
            assert_eq!(page.append_utf16(-1_234_567_890_123, &mut packed), Some(()));
            assert_eq!(packed, [0x200f, 0x0663, 0xd83d, 0xdcc5]);
            assert_eq!(page.append_utf16(0, &mut packed), Some(()));
            let before = packed.clone();
            assert_eq!(&before[4..], &[0x03b1; 180]);
            for ms in [1, 2, 3, 4, 5, i64::MIN, i64::MAX] {
                assert_eq!(page.append_utf16(ms, &mut packed), None);
                assert_eq!(packed, before);
            }
            drop(page);
            assert_eq!(take(), ["close formatter", "unload"]);
        }
    }

    #[test]
    fn invalid_zone_and_unknown_zone_never_become_utc() {
        for id in ["", "invalid", "Etc/Unknown"] {
            let zone: Vec<_> = id.encode_utf16().collect();
            assert!(unsafe { PAGE.inbox_full(PATTERNS, c"fr_CA", &zone, HourCycle::Locale, Library) }.is_none());
            assert_eq!(take(), ["unload"]);
        }
        // Date opener rejects this test zone after the generator succeeds.
        let zone: Vec<_> = "Asia/Tokyo".encode_utf16().collect();
        assert!(unsafe { PAGE.inbox_full(PATTERNS, c"fr_CA", &zone, HourCycle::H24, Library) }.is_none());
        assert_eq!(take(), ["generator", "24h", "close generator", "unload"]);
    }
}
