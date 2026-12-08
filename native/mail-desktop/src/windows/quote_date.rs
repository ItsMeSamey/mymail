//! Windows 10 1903+ supplies unversioned ICU C entry points in system icu.dll.
//! Older hosts can still edit replies; they get the undated stock caption.
use super::api::{LoadLibraryExW, LOAD_LIBRARY_SEARCH_SYSTEM32};
use crate::quote_date::Api;
use std::{ffi::c_char, mem};

type FarProc = unsafe extern "system" fn() -> isize;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetSystemDirectoryW(buffer: *mut u16, size: u32) -> u32;
    fn GetProcAddress(module: isize, name: *const c_char) -> Option<FarProc>;
    fn FreeLibrary(module: isize) -> i32;
}

struct Module(isize);
impl Drop for Module {
    fn drop(&mut self) { unsafe { FreeLibrary(self.0); } }
}

fn system_path() -> Option<Vec<u16>> {
    let mut path = vec![0u16; 260];
    let system_dir = |buf: &mut [u16]| unsafe {
        GetSystemDirectoryW(buf.as_mut_ptr(), buf.len() as u32) as usize
    };
    let mut len = system_dir(&mut path);
    if len > path.len() {
        path.resize(len, 0); // Required size includes NUL on insufficient buffer.
        len = system_dir(&mut path);
    }
    if len == 0 || len >= path.len() { return None; }
    path.truncate(len);
    if path.last() != Some(&92) { path.push(92); }
    path.extend("icu.dll\0".encode_utf16());
    Some(path)
}

pub(super) fn format(ms: i64) -> Option<String> {
    let path = system_path()?;
    // Load precisely the OS file, not a same-named app-local module. Restrict
    // its dependencies to System32 too. No process-wide policy or ICU pin.
    let module = unsafe { LoadLibraryExW(path.as_ptr(), 0, LOAD_LIBRARY_SEARCH_SYSTEM32) };
    if module == 0 { return None; }
    let module = Module(module);
    unsafe {
        // GetProcAddress returns FARPROC; these specific SDK icu.h exports use
        // U_EXPORT2 (__cdecl), represented by Api's extern "C" signatures.
        let api = Api {
            open: mem::transmute(GetProcAddress(module.0, c"udat_open".as_ptr())?),
            format: mem::transmute(GetProcAddress(module.0, c"udat_format".as_ptr())?),
            close: mem::transmute(GetProcAddress(module.0, c"udat_close".as_ptr())?),
        };
        api.long_local(ms) // Closes its formatter before our module reference drops.
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn installed_system_formatter_distinguishes_seconds_without_a_mandatory_import() {
        use std::{ffi::OsString, os::windows::ffi::OsStringExt, path::PathBuf};
        let path = system_path().expect("Windows system directory");
        let file = PathBuf::from(OsString::from_wide(path.strip_suffix(&[0]).unwrap()));
        if !file.is_file() {
            assert!(format(0).is_none(), "No private ICU fallback");
            return;
        }
        // LONG time includes seconds in any supported regional locale. This is
        // not the one-minute precision of Mail's feed dates.
        let first = format(1_600_545_600_000).expect("Windows system ICU");
        let later = format(1_600_545_601_000).expect("Windows system ICU");
        assert!(!first.is_empty() && !later.is_empty() && first != later);
    }
}
