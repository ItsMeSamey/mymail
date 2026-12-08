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
