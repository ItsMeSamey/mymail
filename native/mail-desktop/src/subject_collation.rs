//! Android's case-insensitive Subject order compares UTF-16 char units.
use super::Handle;
use std::ffi::{c_char, c_int, c_void};
use std::slice;

type CaseMap = unsafe extern "C" fn(i32) -> i32;

struct CaseMapping {
    upper: CaseMap,
    lower: CaseMap,
    #[cfg(target_os = "windows")]
    _library: crate::windows::quote_date::IcuLibrary,
}

#[cfg(all(target_os = "linux", mail_linux_subject_icu))]
mod system {
    macro_rules! bind {
        ($upper:literal, $lower:literal) => {
            unsafe extern "C" {
                #[link_name = $upper]
                pub(super) fn upper(unit: i32) -> i32;
                #[link_name = $lower]
                pub(super) fn lower(unit: i32) -> i32;
            }
        };
    }
    include!(concat!(env!("OUT_DIR"), "/mail_subject_icu.rs"));
}

impl CaseMapping {
    #[cfg(all(target_os = "linux", mail_linux_subject_icu))]
    fn new() -> Option<Self> {
        Some(Self { upper: system::upper, lower: system::lower })
    }

    #[cfg(target_os = "windows")]
    fn new() -> Option<Self> {
        let (library, upper, lower) = crate::windows::quote_date::IcuLibrary::case_mapping()?;
        Some(Self { upper, lower, _library: library })
    }

    #[cfg(not(any(target_os = "windows", all(target_os = "linux", mail_linux_subject_icu))))]
    fn new() -> Option<Self> {
        None
    }

    fn compare(&self, left: &[u8], right: &[u8]) -> c_int {
        for (left, right) in left.chunks_exact(2).zip(right.chunks_exact(2)) {
            let a = u16::from_ne_bytes([left[0], left[1]]);
            let b = u16::from_ne_bytes([right[0], right[1]]);
            if a == b { continue; }
            // Character.toUpperCase(char) and toLowerCase(char) use the simple
            // ICU mappings. The narrowing preserves Java's char overloads.
            let (a, b) = unsafe { ((self.upper)(a.into()) as u16, (self.upper)(b.into()) as u16) };
            if a == b { continue; }
            let (a, b) = unsafe { ((self.lower)(a.into()) as u16, (self.lower)(b.into()) as u16) };
            if a != b {
                return i32::from(a) - i32::from(b);
            }
        }
        (left.len() / 2) as c_int - (right.len() / 2) as c_int
    }
}

type Compare = unsafe extern "system" fn(Handle, c_int, *const c_void, c_int, *const c_void) -> c_int;
type Destroy = unsafe extern "system" fn(Handle);

#[cfg_attr(target_os = "linux", link(name = "libsqlite3.so.0", kind = "dylib", modifiers = "+verbatim"))]
#[cfg_attr(target_os = "windows", link(name = "winsqlite3", kind = "raw-dylib"))]
unsafe extern "system" {
    fn sqlite3_create_collation_v2(
        db: Handle, name: *const c_char, encoding: c_int, data: Handle,
        compare: Compare, destroy: Destroy,
    ) -> c_int;
}

pub(super) fn register(db: Handle) {
    let Some(mapping) = CaseMapping::new() else { return };
    const SQLITE_UTF16: c_int = 4;
    let data = Box::into_raw(Box::new(mapping)).cast();
    let rc = unsafe { sqlite3_create_collation_v2(db, c"MAIL_SUBJECT_CI".as_ptr(), SQLITE_UTF16,
        data, compare, destroy) };
    if rc != 0 {
        // Unlike create_function_v2, SQLite leaves pArg with us on failure.
        unsafe { destroy(data) };
    }
}

unsafe extern "system" fn destroy(data: Handle) {
    drop(unsafe { Box::from_raw(data.cast::<CaseMapping>()) });
}

unsafe extern "system" fn compare(
    data: Handle, left_len: c_int, left: *const c_void, right_len: c_int, right: *const c_void,
) -> c_int {
    let mapping = unsafe { &*data.cast::<CaseMapping>() };
    // SQLite supplies native-endian UTF-16 and byte counts. Borrow byte spans
    // only for this callback, since the addresses need not be u16-aligned.
    let bytes = |p: *const c_void, len: c_int| if len > 0 && !p.is_null() {
        unsafe { slice::from_raw_parts(p.cast::<u8>(), len as usize) }
    } else {
        &[]
    };
    mapping.compare(bytes(left, left_len), bytes(right, right_len))
}

#[cfg(test)]
pub(crate) fn subject_mapping_available() -> bool { CaseMapping::new().is_some() }

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{store::{sqlite3_column_int64, Store}, tests::Fixture};

    #[test]
    fn subject_case_compares_units_including_unaligned_text_and_embedded_nul() {
        let Some(mapping) = CaseMapping::new() else { return };
        let native_units = |text: &str| text.encode_utf16().flat_map(u16::to_ne_bytes).collect::<Vec<_>>();
        let cmp = |left, right| mapping.compare(&native_units(left), &native_units(right)).signum();

        assert_eq!(cmp("K", "K"), 0);
        assert_eq!(cmp("Σ", "ς"), 0);
        assert_eq!(cmp("ᾀ", "ᾈ"), 0);
        assert_eq!(cmp("ß", "SS"), 1);
        assert_eq!(cmp("İ", "ı"), 0);
        assert_eq!(cmp("é", "e\u{301}"), 1);
        assert_eq!(cmp("𐐀", "𐐨"), -1); // Deseret casing would tie if decoded as scalars.
        assert_eq!(cmp("a\0z", "A\0b"), 1);
        assert_eq!(cmp("a", "A\0"), -1);
        assert_eq!(cmp("\0a", ""), 1);

        #[repr(align(2))]
        struct Unaligned([u8; 3]);
        let mut left = Unaligned([0; 3]);
        left.0[1..].copy_from_slice(&u16::from(b'A').to_ne_bytes());
        let right = u16::from(b'a').to_ne_bytes();
        let data = (&mapping as *const CaseMapping).cast_mut().cast();
        assert_eq!(unsafe { compare(data, 2, left.0[1..].as_ptr().cast(), 2, right.as_ptr().cast()) }, 0);
        assert_eq!(unsafe { compare(data, 0, std::ptr::null(), 0, std::ptr::null()) }, 0);
    }

    #[test]
    fn each_open_store_exposes_subject_collation_when_system_icu_is_available() {
        let fixture = Fixture::new();
        fixture.populate();
        let available = CaseMapping::new().is_some();
        let first = Store::open(&fixture.path()).unwrap();
        let second = Store::open(&fixture.path()).unwrap();
        for store in [first, second] {
            let mut cap = store.prepare(c"SELECT count(*) FROM pragma_collation_list WHERE name='MAIL_SUBJECT_CI'", &[]).unwrap();
            assert!(cap.next().unwrap());
            assert_eq!(unsafe { sqlite3_column_int64(cap.raw, 0) }, available as i64);
            if available {
                let mut cmp = store.prepare(c"SELECT 'K' COLLATE MAIL_SUBJECT_CI = 'K',
                    '𐐀' COLLATE MAIL_SUBJECT_CI < '𐐨',
                    CAST(X'61007A' AS TEXT) COLLATE MAIL_SUBJECT_CI > CAST(X'410062' AS TEXT)", &[]).unwrap();
                assert!(cmp.next().unwrap());
                assert!((0..3).all(|col| unsafe { sqlite3_column_int64(cmp.raw, col) } == 1));
            }
        }
    }
}
