//! Discover the native system ICU C ABI at build time. No target code is run;
//! header renaming (including unversioned names) belongs to the target ICU.
use std::{fs, path::Path};

pub(super) fn configure(out: &Path) {
    println!("cargo:rerun-if-changed=linux_quote_icu.rs");
    let Ok(lib) = pkg_config::Config::new().statik(false).cargo_metadata(false).probe("icu-i18n")
        else { return };
    // Support the shared libraries advertised by the system package. A
    // runtime-only installation or a stale .pc with missing linker names
    // cannot enable this optional binding. Don't accidentally bundle ICU.
    if lib.libs.is_empty() || !lib.link_files.is_empty() || !lib.ld_args.is_empty() { return; }
    for name in &lib.libs {
        let Some(file) = lib.link_paths.iter().map(|p| p.join(format!("lib{name}.so"))).find(|p| p.is_file())
            else { return };
        println!("cargo:rerun-if-changed={}", file.display());
    }
    for include in &lib.include_paths {
        let headers = include.join("unicode");
        if headers.is_dir() { println!("cargo:rerun-if-changed={}", headers.display()); }
    }
    let header = out.join("mail_quote_icu.h");
    fs::write(&header, "#include <unicode/udat.h>
MAIL_QUOTE_SYMBOLS udat_open udat_format udat_close
#if defined(__has_include)
#if __has_include(<unicode/unum.h>)
#include <unicode/unum.h>
MAIL_COUNT_SYMBOLS unum_open unum_formatInt64 unum_close
#endif
#if __has_include(<unicode/uchar.h>)
#include <unicode/uchar.h>
MAIL_SUBJECT_SYMBOLS u_toupper u_tolower
#endif
#if __has_include(<unicode/udatpg.h>)
#include <unicode/udatpg.h>
MAIL_INBOX_SYMBOLS udatpg_open udatpg_getBestPattern udatpg_close ucal_getCanonicalTimeZoneID
#endif
#endif
").expect("write ICU header query");
    let mut cpp = cc::Build::new();
    cpp.includes(&lib.include_paths).file(header).flag("-P");
    for (k, v) in &lib.defines { cpp.define(k, v.as_deref()); }
    let Ok(bytes) = cpp.try_expand() else { return };
    let Ok(expanded) = std::str::from_utf8(&bytes) else { return };
    fn binding(expanded: &str, tag: &str, n: usize) -> Option<String> {
        let line = expanded.lines().find_map(|line| line.strip_prefix(tag))?;
        let names: Vec<_> = line.split_ascii_whitespace().collect();
        // Only a single external C identifier per operation enters Rust source.
        if names.len() != n || !names.iter().all(|name| {
            let mut bytes = name.bytes();
            bytes.next().is_some_and(|b| b.is_ascii_alphabetic() || b == b'_') &&
                bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
        }) { return None; }
        Some(format!("bind!({});\n", names.iter().map(|s| format!("{s:?}")).collect::<Vec<_>>().join(", ")))
    }
    let Some(quote) = binding(expanded, "MAIL_QUOTE_SYMBOLS ", 3) else { return };
    fs::write(out.join("mail_quote_icu.rs"), quote).expect("write quote ICU link names");
    if let Some(inbox) = binding(expanded, "MAIL_INBOX_SYMBOLS ", 4) {
        fs::write(out.join("mail_inbox_icu.rs"), inbox).expect("write Inbox ICU link names");
        println!("cargo:rustc-cfg=mail_linux_inbox_icu");
    }
    if let Some(subject) = binding(expanded, "MAIL_SUBJECT_SYMBOLS ", 2) {
        fs::write(out.join("mail_subject_icu.rs"), subject).expect("write Subject ICU link names");
        println!("cargo:rustc-cfg=mail_linux_subject_icu");
    }
    if let Some(count) = binding(expanded, "MAIL_COUNT_SYMBOLS ", 3) {
        fs::write(out.join("mail_count_icu.rs"), count).expect("write folder count ICU link names");
        println!("cargo:rustc-cfg=mail_linux_count_icu");
    }
    for p in &lib.link_paths { println!("cargo:rustc-link-search=native={}", p.display()); }
    for l in &lib.libs { println!("cargo:rustc-link-lib=dylib={l}"); }
    println!("cargo:rustc-cfg=mail_linux_icu");
}
