//! Linux integration for the Mail desktop window.
mod file_lock;
pub(crate) use file_lock::try_exclusive;
pub mod service;
mod maildir_watch;
pub mod worker;

/// ICU wants the territory and modifiers, not the POSIX codeset (otherwise
/// ar_EG.UTF-8 can lose Egypt's numbering system).
#[cfg(any(mail_linux_count_icu, mail_linux_inbox_icu, test))]
pub(crate) fn icu_locale(raw: &std::ffi::CStr) -> Option<std::ffi::CString> {
    let raw = raw.to_str().ok()?;
    let (base, modifier) = raw.split_at(raw.find('@').unwrap_or(raw.len()));
    let base = base.split('.').next()?;
    if base.is_empty() { return None; }
    let base = if matches!(base, "C" | "POSIX") { "en_US_POSIX" } else { base };
    std::ffi::CString::new(format!("{base}{modifier}")).ok()
}

#[cfg(test)]
#[test]
fn icu_locales_keep_region_and_numbering_modifiers_without_the_codeset() {
    for (raw, expected) in [(c"ar_EG.UTF-8", c"ar_EG"), (c"en_US.utf8@numbers=arab", c"en_US@numbers=arab"),
        (c"ar-EG-u-nu-latn", c"ar-EG-u-nu-latn"), (c"C.UTF-8", c"en_US_POSIX")] {
        assert_eq!(icu_locale(raw).unwrap().as_c_str(), expected);
    }
}

pub fn background(profile: &std::path::Path) -> Result<(), String> {
    worker::serve(profile, || crate::sync::run_pending(profile))
}
