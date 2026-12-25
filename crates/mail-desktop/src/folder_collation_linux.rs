use std::{ffi::{c_char, c_void, CStr}, ptr};

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_utf8_normalize(text: *const c_char, len: isize, mode: i32) -> *mut c_char;
    fn g_utf8_to_ucs4_fast(text: *const c_char, len: isize, written: *mut libc::c_long) -> *mut u32;
    fn g_free(data: *mut c_void);
}
unsafe extern "C" {
    // Linux wchar_t holds a Unicode scalar in 32 bits.
    fn wcsxfrm_l(dst: *mut u32, src: *const u32, size: usize, locale: libc::locale_t) -> usize;
}

pub(super) struct FolderCollator(libc::locale_t);

impl FolderCollator {
    pub(super) fn new() -> Option<Self> {
        // Cold startup reads folders before GTK initializes the global locale.
        Self::for_locale(c"").or_else(|| Self::for_locale(c"C"))
    }

    fn for_locale(name: &CStr) -> Option<Self> {
        let locale = unsafe { libc::newlocale(libc::LC_COLLATE_MASK, name.as_ptr(), ptr::null_mut()) };
        (!locale.is_null()).then(|| Self(locale))
    }

    pub(super) fn sort_key(&self, name: &str) -> Option<Vec<u8>> {
        if name.as_bytes().contains(&0) { return None; }
        unsafe {
            // NFC, rather than GLib's compatibility-folding g_utf8_collate_key.
            const G_NORMALIZE_DEFAULT_COMPOSE: i32 = 1;
            let nfc = g_utf8_normalize(name.as_ptr().cast(), name.len() as isize, G_NORMALIZE_DEFAULT_COMPOSE);
            if nfc.is_null() { return None; }
            let wide = g_utf8_to_ucs4_fast(nfc, -1, ptr::null_mut());
            g_free(nfc.cast());
            if wide.is_null() { return None; }
            let key = self.wide_key(wide);
            g_free(wide.cast());
            key
        }
    }

    unsafe fn wide_key(&self, text: *const u32) -> Option<Vec<u8>> {
        // Common folder names need one transform. Retry long names at their exact size.
        let mut local = [0u32; 128];
        let count = wcsxfrm_l(local.as_mut_ptr(), text, local.len(), self.0);
        let mut long = Vec::new();
        let weights = if count < local.len() {
            &local[..count]
        } else {
            long.try_reserve_exact(count.checked_add(1)?).ok()?;
            if wcsxfrm_l(long.as_mut_ptr(), text, long.capacity(), self.0) != count { return None; }
            long.set_len(count);
            &long[..]
        };
        // SQLite compares BLOBs lexicographically, independent of host byte order.
        Some(weights.iter().flat_map(|weight| weight.to_be_bytes()).collect())
    }
}

impl Drop for FolderCollator {
    fn drop(&mut self) { unsafe { libc::freelocale(self.0) } }
}

#[cfg(test)]
#[test]
fn canonical_folder_names_tie_without_folding_distinct_source_characters() {
    let collator = FolderCollator::for_locale(c"C").unwrap();
    let key = |name: &str| collator.sort_key(name).unwrap();
    assert_eq!(key("Café"), key("Cafe\u{301}"));
    assert_ne!(key("①"), key("1"));
    assert!(key("Z") < key("📨"));
    assert!(key("a") < key(&"a".repeat(512)));
    assert!(collator.sort_key("a\0b").is_none());
}

#[cfg(test)]
#[test]
#[ignore = "requires installed German and Swedish UTF-8 locale data"]
fn simultaneous_locales_tailor_folder_order_independently() {
    let german = FolderCollator::for_locale(c"de_DE.UTF-8").unwrap();
    let swedish = FolderCollator::for_locale(c"sv_SE.UTF-8").unwrap();
    assert!(german.sort_key("ä").unwrap() < german.sort_key("z").unwrap());
    assert!(swedish.sort_key("z").unwrap() < swedish.sort_key("a\u{308}").unwrap());
}
