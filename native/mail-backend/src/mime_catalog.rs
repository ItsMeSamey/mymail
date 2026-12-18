use core::ffi::{c_char, CStr};

const POOL: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/mime_pool"));
const FORWARD: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/mime_forward"));
const REVERSE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/mime_reverse"));

fn entry(bytes: &[u8]) -> &'static CStr {
    let offset = u16::from_le_bytes([bytes[0], bytes[1]]) as usize;
    CStr::from_bytes_until_nul(&POOL[offset..]).unwrap()
}

fn lookup(key: &[u8], reverse: bool) -> Option<&'static CStr> {
    let index = if reverse { REVERSE } else { FORWARD };
    let rows = index.as_chunks::<4>().0;
    let i = rows.binary_search_by(|row| entry(row).to_bytes().cmp(key)).ok()?;
    Some(entry(&rows[i][2..]))
}

/// The caller supplies a NUL-terminated, lowercased key for this call. Results
/// are static ASCII strings (including the empty extension), or null on a miss.
#[no_mangle]
pub unsafe extern "C" fn mail_mime_catalog_v1(key: *const c_char, reverse: bool) -> *const c_char {
    if key.is_null() {
        return core::ptr::null();
    }
    let key = unsafe { CStr::from_ptr(key) };
    lookup(key.to_bytes(), reverse).map_or(core::ptr::null(), CStr::as_ptr)
}

/// Safe reverse lookup using the same first-match MIME catalog as the ABI.
/// Empty extensions remain present; callers decide whether to append a dot.
pub fn mime_extension(mime_type: &str) -> Option<&'static str> {
    let lower = mime_type.to_ascii_lowercase();
    lookup(lower.as_bytes(), true)?.to_str().ok()
}

/// Safe forward lookup; shares the original catalog and casing policy.
pub fn mime_type_by_extension(extension: &str) -> Option<&'static str> {
    let lower = extension.to_ascii_lowercase();
    lookup(lower.as_bytes(), false)?.to_str().ok()
}
