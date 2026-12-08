//! Transient Windows NLS keys for folder names in one user's regional sort order.
use std::{ffi::c_void, ptr};

const LOCALE_NAME_MAX_LENGTH: usize = 85; // Includes the terminating NUL.
const MAX_NAME_CHARS: usize = 512; // Matches the folder query's substring bound.
const LCMAP_SORTKEY: u32 = 0x400;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetUserDefaultLocaleName(name: *mut u16, capacity: i32) -> i32;
    fn LCMapStringEx(
        locale: *const u16, flags: u32, source: *const u16, source_units: i32,
        key: *mut u8, key_bytes: i32, version: *const c_void, reserved: *mut c_void, handle: isize,
    ) -> i32;
}

#[link(name = "normaliz")]
unsafe extern "system" {
    fn NormalizeString(form: i32, source: *const u16, units: i32, dest: *mut u16, capacity: i32) -> i32;
}

pub(super) struct FolderCollator {
    locale: [u16; LOCALE_NAME_MAX_LENGTH],
}

impl FolderCollator {
    pub(super) fn new() -> Option<Self> {
        let mut locale = [0; LOCALE_NAME_MAX_LENGTH];
        let len = unsafe { GetUserDefaultLocaleName(locale.as_mut_ptr(), locale.len() as i32) };
        (len > 0 && locale.get(len as usize - 1) == Some(&0)).then_some(Self { locale })
    }

    pub(super) fn sort_key(&self, name: &str) -> Option<Vec<u8>> {
        let mut source = [0u16; 2 * MAX_NAME_CHARS];
        let mut units = 0;
        for (index, ch) in name.chars().enumerate() {
            if index == MAX_NAME_CHARS || ch == '\0' { return None; }
            units += ch.encode_utf16(&mut source[units..]).len();
        }
        if name.is_ascii() {
            // LCMapStringEx requires a nonzero input length, including for the empty string.
            return self.map(&source[..units.max(1)]);
        }

        // Canonical normalization retains accents. The workspace accommodates supplementary
        // characters and canonical decomposition of characters excluded from recomposition.
        let mut normalized = [0u16; 8 * MAX_NAME_CHARS];
        let len = unsafe {
            NormalizeString(1, source.as_ptr(), units as i32, normalized.as_mut_ptr(), normalized.len() as i32)
        };
        if len <= 0 { return None; }
        self.map(normalized.get(..len as usize)?)
    }

    fn map(&self, source: &[u16]) -> Option<Vec<u8>> {
        // LCMAP_SORTKEY's output capacity and return value are bytes, including a terminator.
        // Embedded zeros are valid. Keep the complete opaque sequence for bytewise comparison.
        let map = |out, bytes| unsafe {
            LCMapStringEx(self.locale.as_ptr(), LCMAP_SORTKEY, source.as_ptr(), source.len() as i32,
                out, bytes, ptr::null(), ptr::null_mut(), 0)
        };
        let len = map(ptr::null_mut(), 0);
        if !(1..=65_536).contains(&len) { return None; }
        let mut key = vec![0; len as usize];
        (map(key.as_mut_ptr(), len) == len).then_some(key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nls_keys_follow_the_regional_order_and_tie_canonical_equivalents() {
        let named = |name: &str| {
            let mut locale = [0; LOCALE_NAME_MAX_LENGTH];
            for (dest, unit) in locale.iter_mut().zip(name.encode_utf16()) { *dest = unit; }
            FolderCollator { locale }
        };
        let swedish = named("sv-SE");
        let german = named("de-DE");
        let key = |c: &FolderCollator, name: &str| c.sort_key(name).unwrap();
        assert!(key(&swedish, "Ä") > key(&swedish, "Z"));
        assert!(key(&german, "Ä") < key(&german, "Z"));
        assert_eq!(key(&swedish, "Ä"), key(&swedish, "A\u{308}"));
        assert_eq!(key(&german, "e\u{301}\u{323}"), key(&german, "e\u{323}\u{301}"));
        assert_ne!(key(&german, "A"), key(&german, "a"));
        assert_ne!(key(&german, "E"), key(&german, "É"));
        let current = FolderCollator::new().unwrap();
        assert!(current.sort_key("").is_some());
        assert!(current.sort_key(&"📁".repeat(MAX_NAME_CHARS)).is_some());
        assert!(current.sort_key(&"a".repeat(MAX_NAME_CHARS + 1)).is_none());
        assert!(current.sort_key("a\0b").is_none());
    }
}
