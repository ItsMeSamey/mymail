//! Resolve the process's ordered GTK language preferences once at startup.
use crate::catalog::{append_preference, FolderNames};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ffi::{c_char, CStr, CString};
use std::sync::OnceLock;

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_get_locale_variants(locale: *const c_char) -> *mut *mut c_char;
    fn g_strfreev(strings: *mut *mut c_char);
    fn g_get_language_names() -> *const *const c_char;
}

pub(super) fn catalogs() -> &'static [&'static str] {
    static NAMES: OnceLock<Box<[String]>> = OnceLock::new();
    static IDS: OnceLock<Box<[&str]>> = OnceLock::new();

    IDS.get_or_init(|| NAMES.get_or_init(locale_names).iter().map(String::as_str).collect())
}

pub(super) fn folder_names() -> &'static FolderNames {
    static FOLDERS: OnceLock<FolderNames> = OnceLock::new();
    FOLDERS.get_or_init(|| FolderNames::from_ids(catalogs()))
}

fn locale_names() -> Box<[String]> {
    let mut ids = Vec::new();
    // GLib owns this NULL-terminated list and all its strings.
    unsafe {
        let mut p = g_get_language_names();
        while !(*p).is_null() {
            let first = *p;
            if let Ok(locale) = CStr::from_ptr(first).to_str() {
                append_preference(&mut ids, locale);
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
    ids.into_boxed_slice()
}

pub(super) fn caption(key: PaneLabel) -> &'static CStr {
    static LABELS: OnceLock<[CString; PaneLabel::ALL.len()]> = OnceLock::new();
    &LABELS.get_or_init(|| {
        let ids = catalogs();
        PaneLabel::ALL.map(|key| CString::new(key.label(ids)).expect("NUL in pane translation"))
    })[key.index()]
}

pub(super) fn no_subject() -> &'static str {
    smallthingz_native_ui::mail::draft_labels::DraftLabel::NoSubject.label(catalogs())
}

// Catalog strings are plain text. Escape literal underscores and retain each
// command's shortcut, including in scripts without a matching Latin letter.
pub(super) fn mnemonic(text: &str, shortcut: char, more: bool) -> CString {
    let at = text.find(|c: char| c.eq_ignore_ascii_case(&shortcut));
    let mut marked = String::with_capacity(text.len() + 8);
    for (i, c) in text.char_indices() {
        if Some(i) == at || c == '_' {
            marked.push('_');
        }
        marked.push(c);
    }
    if more {
        marked.push('…');
    }
    if at.is_none() {
        marked.push_str(" (_");
        marked.push(shortcut.to_ascii_uppercase());
        marked.push(')');
    }
    super::gtk::cstring(&marked)
}
