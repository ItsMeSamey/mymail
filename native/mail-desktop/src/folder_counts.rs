//! Android's full folder state descriptions use decimal digits without grouping.
pub(crate) fn number(value: u64) -> String {
    #[cfg(mail_linux_count_icu)]
    if let Some(text) = i64::try_from(value).ok().and_then(system::number) { return text; }
    value.to_string()
}

#[cfg(mail_linux_count_icu)]
mod system {
    use std::{ffi::{c_char, c_void, CStr}, ptr::{self, NonNull}};

    macro_rules! bind {
        ($open:literal, $format:literal, $close:literal) => {
            unsafe extern "C" {
                #[link_name = $open]
                fn open(style: i32, pattern: *const u16, len: i32, locale: *const c_char,
                    error: *mut c_void, status: *mut i32) -> *mut c_void;
                #[link_name = $format]
                fn format(fmt: *const c_void, value: i64, out: *mut u16, cap: i32,
                    field: *mut c_void, status: *mut i32) -> i32;
                #[link_name = $close]
                fn close(fmt: *mut c_void);
            }
        }
    }
    include!(concat!(env!("OUT_DIR"), "/mail_count_icu.rs"));

    unsafe extern "C" { fn g_get_language_names() -> *const *const c_char; }
    struct Decimal(NonNull<c_void>);
    impl Drop for Decimal {
        fn drop(&mut self) { unsafe { close(self.0.as_ptr()); } }
    }
    impl Decimal {
        fn new() -> Option<Self> {
            let mut status = 0;
            let pattern = u16::from(b'0');
            let fmt = unsafe {
                let names = g_get_language_names();
                if names.is_null() || (*names).is_null() { return None; }
                let locale = crate::linux_platform::icu_locale(CStr::from_ptr(*names))?;
                open(0, &pattern, 1, locale.as_ptr(), ptr::null_mut(), &mut status)
            };
            let fmt = Self(NonNull::new(fmt)?);
            (status <= 0).then_some(fmt)
        }
    }
    pub(super) fn number(value: i64) -> Option<String> {
        thread_local! { static DECIMAL: Option<Decimal> = Decimal::new(); }
        DECIMAL.with(|slot| {
            let mut text = [0u16; 64];
            let mut status = 0;
            let len = unsafe { format(slot.as_ref()?.0.as_ptr(), value, text.as_mut_ptr(), text.len() as i32,
                ptr::null_mut(), &mut status) };
            if status > 0 || len <= 0 { return None; }
            String::from_utf16(text.get(..len as usize)?).ok()
        })
    }
}
