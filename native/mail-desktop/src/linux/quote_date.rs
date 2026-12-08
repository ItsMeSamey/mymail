//! Only a qualified native ICU supplies Android's localized LONG date/time.
//! Cross and runtime-only builds retain the same stock no-date attribution.
#[cfg(mail_linux_icu)]
mod system {
    use std::ffi::{c_char, c_void};

    macro_rules! bind {
        ($open:literal, $format:literal, $close:literal) => {
            unsafe extern "C" {
                #[link_name = $open]
                fn open(time: i32, date: i32, locale: *const c_char, tz: *const u16, tz_len: i32,
                    pattern: *const u16, pattern_len: i32, status: *mut i32) -> *mut c_void;
                #[link_name = $format]
                fn format(fmt: *const c_void, ms: f64, buf: *mut u16, len: i32,
                    position: *mut c_void, status: *mut i32) -> i32;
                #[link_name = $close]
                fn close(fmt: *mut c_void);
            }
        };
    }
    include!(concat!(env!("OUT_DIR"), "/mail_quote_icu.rs"));
    pub(super) const API: crate::quote_date::Api = crate::quote_date::Api { open, format, close };
}

pub(super) fn local(ms: i64) -> Option<String> {
    #[cfg(mail_linux_icu)]
    { unsafe { system::API.long_local(ms) } }
    #[cfg(not(mail_linux_icu))]
    { let _ = ms; None }
}

#[cfg(mail_linux_inbox_icu)]
pub(super) mod inbox {
    use crate::quote_date::{FullDate, HourCycle, PatternApi};
    use std::ffi::{c_char, c_void, CStr, CString};

    macro_rules! bind {
        ($open:literal, $best:literal, $close:literal, $zone:literal) => {
            unsafe extern "C" {
                #[link_name = $open] fn open(locale: *const c_char, status: *mut i32) -> *mut c_void;
                #[link_name = $best] fn best(generator: *mut c_void, skeleton: *const u16, len: i32,
                    result: *mut u16, cap: i32, status: *mut i32) -> i32;
                #[link_name = $close] fn close(generator: *mut c_void);
                #[link_name = $zone] fn canonical_zone(id: *const u16, len: i32,
                    result: *mut u16, cap: i32, system: *mut i8, status: *mut i32) -> i32;
            }
        };
    }
    include!(concat!(env!("OUT_DIR"), "/mail_inbox_icu.rs"));

    pub(in crate::linux) fn formatter(zone: &CStr, hour24: Option<bool>) -> Option<FullDate<()>> {
        // LC_TIME may differ from the gettext message language. Strip only
        // the POSIX codeset; ICU still needs region and calendar modifiers.
        let raw = unsafe { libc::setlocale(libc::LC_TIME, std::ptr::null()) };
        if raw.is_null() { return None; }
        let raw = unsafe { CStr::from_ptr(raw) }.to_str().ok()?;
        let (base, modifier) = raw.split_at(raw.find('@').unwrap_or(raw.len()));
        let base = base.split('.').next()?;
        let base = if matches!(base, "C" | "POSIX") { "en_US_POSIX" } else { base };
        let locale = CString::new(format!("{base}{modifier}")).ok()?;
        let zone: Vec<_> = zone.to_str().ok()?.encode_utf16().collect();
        let cycle = match hour24 { Some(true) => HourCycle::H24, Some(false) => HourCycle::H12, None => HourCycle::Locale };
        unsafe { super::system::API.inbox_full(PatternApi { open, best, close, canonical_zone }, &locale, &zone, cycle, ()) }
    }
}
