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
    fs::write(&header, "#include <unicode/udat.h>\nMAIL_QUOTE_SYMBOLS udat_open udat_format udat_close\n")
        .expect("write ICU header query");
    let mut cpp = cc::Build::new();
    cpp.includes(&lib.include_paths).file(header).flag("-P");
    for (k, v) in &lib.defines { cpp.define(k, v.as_deref()); }
    let Ok(bytes) = cpp.try_expand() else { return };
    let Ok(expanded) = std::str::from_utf8(&bytes) else { return };
    let Some(line) = expanded.lines().find_map(|s| s.strip_prefix("MAIL_QUOTE_SYMBOLS ")) else { return };
    let mut names = line.split_ascii_whitespace();
    let (Some(open), Some(format), Some(close), None) = (names.next(), names.next(), names.next(), names.next()) else { return };
    // Only a single external C identifier per operation may enter Rust source.
    if ![open, format, close].iter().all(|name| {
        let mut bytes = name.bytes();
        bytes.next().is_some_and(|b| b.is_ascii_alphabetic() || b == b'_') &&
            bytes.all(|b| b.is_ascii_alphanumeric() || b == b'_')
    }) { return; }
    fs::write(out.join("mail_quote_icu.rs"), format!("bind!({open:?}, {format:?}, {close:?});\n"))
        .expect("write ICU link names");
    for p in &lib.link_paths { println!("cargo:rustc-link-search=native={}", p.display()); }
    for l in &lib.libs { println!("cargo:rustc-link-lib=dylib={l}"); }
    println!("cargo:rustc-cfg=mail_linux_icu");
}
