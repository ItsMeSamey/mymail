//! SHA-256 via Windows CNG; credentials are generic, local-machine persistent
//! items in this desktop user's Credential Manager, never roaming or domain logins.
use super::UNAVAILABLE;
use std::ptr;

#[link(name = "bcrypt")]
unsafe extern "system" {
    fn BCryptHash(algorithm: usize, secret: *const u8, secret_len: u32, data: *const u8,
        data_len: u32, output: *mut u8, output_len: u32) -> i32;
}

pub(super) fn digest(data: &[u8]) -> Result<String, &'static str> {
    use std::fmt::Write;
    const BCRYPT_SHA256_ALG_HANDLE: usize = 0x41;
    let mut bytes = [0u8; 32];
    let count = u32::try_from(data.len()).map_err(|_| UNAVAILABLE)?;
    if unsafe { BCryptHash(BCRYPT_SHA256_ALG_HANDLE, ptr::null(), 0, data.as_ptr(), count,
        bytes.as_mut_ptr(), 32) } < 0 { return Err(UNAVAILABLE); }
    let mut output = String::with_capacity(64);
    for byte in bytes { write!(output, "{byte:02x}").map_err(|_| UNAVAILABLE)?; }
    Ok(output)
}

#[cfg(not(test))]
mod credential_manager {
    use super::super::*;
    use std::{ffi::c_void, ptr};

    #[repr(C)]
    struct Credential {
        flags: u32, kind: u32, target: *mut u16, comment: *mut u16, written: [u32; 2],
        size: u32, bytes: *mut u8, persistence: u32, count: u32, attributes: *mut c_void,
        alias: *mut u16, user: *mut u16,
    }

    #[link(name = "advapi32")]
    unsafe extern "system" {
        fn CredReadW(target: *const u16, kind: u32, flags: u32, found: *mut *mut Credential) -> i32;
        fn CredWriteW(item: *const Credential, flags: u32) -> i32;
        fn CredDeleteW(target: *const u16, kind: u32, flags: u32) -> i32;
        fn CredFree(block: *mut c_void);
    }
    const GENERIC: u32 = 1;
    const LOCAL_MACHINE: u32 = 2;
    const ERROR_NOT_FOUND: i32 = 1168;
    fn target(key: &Key) -> Vec<u16> { key.0.encode_utf16().chain([0]).collect() }

    impl Store for Platform {
        fn get(&self, key: &Key) -> Result<Option<Credentials>, &'static str> {
            let target = target(key);
            let mut found = ptr::null_mut();
            if unsafe { CredReadW(target.as_ptr(), GENERIC, 0, &mut found) } == 0 {
                return if std::io::Error::last_os_error().raw_os_error() == Some(ERROR_NOT_FOUND) {
                    Ok(None)
                } else { Err(UNAVAILABLE) };
            }
            let item = unsafe { found.as_ref() }.ok_or(UNAVAILABLE)?;
            let result = if item.kind == GENERIC && item.persistence == LOCAL_MACHINE
                && (1..=MAX_BLOB as u32).contains(&item.size) && !item.bytes.is_null() {
                let blob = unsafe { std::slice::from_raw_parts_mut(item.bytes, item.size as usize) };
                let value = Credentials::from_blob(blob).map(Some);
                for b in blob { unsafe { ptr::write_volatile(b, 0); } }
                value
            } else { Err(UNAVAILABLE) };
            unsafe { CredFree(found.cast()); }
            result
        }

        fn put(&self, key: &Key, value: &Credentials) -> Result<(), &'static str> {
            let mut target = target(key);
            let mut item: Credential = unsafe { std::mem::zeroed() };
            item.kind = GENERIC;
            item.target = target.as_mut_ptr();
            item.size = (value.0.len() - 1) as u32;
            item.bytes = value.0.as_ptr().cast_mut();
            item.persistence = LOCAL_MACHINE;
            if unsafe { CredWriteW(&item, 0) } == 0 { return Err(UNAVAILABLE); }
            Ok(())
        }

        fn remove(&self, key: &Key) -> Result<(), &'static str> {
            if unsafe { CredDeleteW(target(key).as_ptr(), GENERIC, 0) } == 0 { return Err(UNAVAILABLE); }
            Ok(())
        }
    }
}
