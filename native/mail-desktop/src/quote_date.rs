//! The original sent instant in Android's quoted-reply attribution uses a
//! LONG date and LONG time in the default locale and local time zone.
use std::ffi::{c_char, c_void};
use std::ptr::{self, NonNull};

const UDAT_LONG: i32 = 1;
const U_BUFFER_OVERFLOW_ERROR: i32 = 15;

#[derive(Clone, Copy)]
pub(crate) struct Api {
    pub(crate) open: unsafe extern "C" fn(i32, i32, *const c_char, *const u16, i32, *const u16, i32, *mut i32) -> *mut c_void,
    pub(crate) format: unsafe extern "C" fn(*const c_void, f64, *mut u16, i32, *mut c_void, *mut i32) -> i32,
    pub(crate) close: unsafe extern "C" fn(*mut c_void),
}

struct Formatter(NonNull<c_void>, unsafe extern "C" fn(*mut c_void));

impl Drop for Formatter {
    fn drop(&mut self) { unsafe { (self.1)(self.0.as_ptr()) } }
}

impl Api {
    /// # Safety
    /// All three pointers must be functions of the same live ICU library.
    pub(crate) unsafe fn long_local(&self, ms: i64) -> Option<String> {
        // UDate is a double in milliseconds, not seconds. Never round a
        // damaged/unrepresentable timestamp into a different instant.
        const EXACT_MS: i64 = 1 << 53;
        if !(-EXACT_MS..=EXACT_MS).contains(&ms) { return None; }
        let mut status = 0;
        let raw = (self.open)(UDAT_LONG, UDAT_LONG, ptr::null(), ptr::null(), 0, ptr::null(), 0, &mut status);
        let formatter = Formatter(NonNull::new(raw)?, self.close);
        if status > 0 { return None; } // ICU successes include negative warnings.

        let write = |buf: &mut [u16]| {
            let mut status = 0;
            let n = (self.format)(formatter.0.as_ptr(), ms as f64, buf.as_mut_ptr(), buf.len() as i32, ptr::null_mut(), &mut status);
            (n, status)
        };
        let mut stack = [0u16; 128];
        let (n, status) = write(&mut stack);
        let mut large;
        let (buf, n, status) = if status == U_BUFFER_OVERFLOW_ERROR {
            // Reserve one extra unit for ICU's optional terminator. A system
            // LONG date/time is bounded UI text, not a message-sized field.
            if !(stack.len() as i32..=4096).contains(&n) { return None; }
            large = vec![0u16; n as usize + 1];
            let (n, status) = write(&mut large);
            (&large[..], n, status)
        } else { (&stack[..], n, status) };
        if status > 0 || n <= 0 { return None; }
        let units = buf.get(..n as usize)?;
        if units.contains(&0) { return None; }
        String::from_utf16(units).ok()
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
}
