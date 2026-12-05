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
