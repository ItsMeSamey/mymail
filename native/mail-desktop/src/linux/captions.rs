//! Resolve the process's ordered GTK language preferences once at startup.
use crate::catalog::preferred_id;
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ffi::{c_char, CStr, CString};
use std::sync::OnceLock;

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_get_locale_variants(locale: *const c_char) -> *mut *mut c_char;
    fn g_strfreev(strings: *mut *mut c_char);
    fn g_get_language_names() -> *const *const c_char;
}

pub(super) fn caption(key: PaneLabel) -> &'static CStr {
    static LABELS: OnceLock<[CString; 6]> = OnceLock::new();
    &LABELS.get_or_init(|| {
        let mut ids = Vec::new();
        // GLib owns this NULL-terminated list and all its strings.
        unsafe {
            let mut p = g_get_language_names();
            while !(*p).is_null() {
                let first = *p;
                if let Ok(locale) = CStr::from_ptr(first).to_str() {
                    ids.extend(preferred_id(locale));
                }
                // GLib expands each preference, e.g. sr_RS@latin also yields
                // sr_RS and sr. Never mistake these for explicit Cyrillic choices.
                p = p.add(1);
                let variants = g_get_locale_variants(first);
                let mut v = variants;
                if !(*v).is_null() {
                    v = v.add(1);
                }
                while !(*v).is_null() && !(*p).is_null()
                    && CStr::from_ptr(*v) == CStr::from_ptr(*p)
                {
                    v = v.add(1);
                    p = p.add(1);
                }
                g_strfreev(variants);
            }
        }
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        use PaneLabel::*;
        [ResizeFolders, ResizeMessages, Folders, Messages, BackToList, SelectMessage]
            .map(|key| CString::new(key.label(&ids)).expect("NUL in pane translation"))
    })[key as usize]
}
