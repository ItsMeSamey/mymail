//! Desktop Secret Service. Load libsecret only on demand so a system with
//! no service still supports offline mail and TLS PREAUTH. All calls that may
//! unlock a collection or block on D-Bus run on a worker, not GTK's main loop.
use super::UNAVAILABLE;
use std::ffi::{c_char, c_void, CStr};

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_compute_checksum_for_data(kind: i32, data: *const u8, len: usize) -> *mut c_char;
    fn g_free(value: *mut c_void);
}

pub(super) fn digest(data: &[u8]) -> Result<String, &'static str> {
    const SHA256: i32 = 2;
    let hash = unsafe { g_compute_checksum_for_data(SHA256, data.as_ptr(), data.len()) };
    if hash.is_null() { return Err(UNAVAILABLE); }
    let text = unsafe { CStr::from_ptr(hash) }.to_str().ok()
        .filter(|s| s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())).map(str::to_owned);
    unsafe { g_free(hash.cast()); }
    text.ok_or(UNAVAILABLE)
}

#[cfg(not(test))]
mod secret_service {
    use super::super::*;
    use std::{ffi::{c_char, c_void, CStr, CString}, ptr, sync::OnceLock};
    type Ptr = *mut c_void;
    type Text = *const c_char;
    type Schema = unsafe extern "C" fn(Text, i32, ...) -> Ptr;
    type Release = unsafe extern "C" fn(Ptr);
    type Lookup = unsafe extern "C" fn(Ptr, Ptr, *mut Ptr, ...) -> *mut c_char;
    type Save = unsafe extern "C" fn(Ptr, Text, Text, Text, Ptr, *mut Ptr, ...) -> i32;
    type Clear = unsafe extern "C" fn(Ptr, Ptr, *mut Ptr, ...) -> i32;

    struct Api {
        schema: Schema, unref: Release, lookup: Lookup, save: Save, clear: Clear,
        free_password: unsafe extern "C" fn(*mut c_char),
    }

    unsafe extern "C" { fn g_error_free(error: Ptr); }

    impl Api {
        fn load() -> Option<Self> {
            // Keep this library loaded for the process lifetime. GLib can
            // register permanent type callbacks on the first use of libsecret.
            let lib = unsafe { libc::dlopen(c"libsecret-1.so.0".as_ptr(), libc::RTLD_LOCAL | libc::RTLD_NOW) };
            if lib.is_null() { return None; }
            macro_rules! bind {
                ($name:expr, $ty:ty) => {{
                    let raw = unsafe { libc::dlsym(lib, $name.as_ptr()) };
                    if raw.is_null() { return None; }
                    unsafe { std::mem::transmute::<Ptr, $ty>(raw) }
                }};
            }
            Some(Self {
                schema: bind!(c"secret_schema_new", Schema), unref: bind!(c"secret_schema_unref", Release),
                lookup: bind!(c"secret_password_lookup_nonpageable_sync", Lookup),
                save: bind!(c"secret_password_store_sync", Save),
                clear: bind!(c"secret_password_clear_sync", Clear),
                free_password: bind!(c"secret_password_free", unsafe extern "C" fn(*mut c_char)),
            })
        }
    }

    struct Item { api: &'static Api, schema: Ptr, key: CString }
    impl Item {
        fn for_key(key: &Key) -> Result<Self, &'static str> {
            static API: OnceLock<Option<Api>> = OnceLock::new();
            let api = API.get_or_init(Api::load).as_ref().ok_or(UNAVAILABLE)?;
            let key = CString::new(key.0.as_bytes()).map_err(|_| UNAVAILABLE)?;
            // Default schema flags require the exact schema name AND binding.
            let schema = unsafe { (api.schema)(c"app.smallthings.email.ImapManualV1".as_ptr(),
                0, c"binding".as_ptr(), 0i32, ptr::null::<c_char>()) };
            if schema.is_null() { return Err(UNAVAILABLE); }
            Ok(Self { api, schema, key })
        }
    }
    impl Drop for Item {
        fn drop(&mut self) { unsafe { (self.api.unref)(self.schema); } }
    }

    fn check(error: Ptr, ok: bool) -> Result<(), &'static str> {
        if !error.is_null() { unsafe { g_error_free(error); } return Err(UNAVAILABLE); }
        ok.then_some(()).ok_or(UNAVAILABLE)
    }

    impl Store for Platform {
        fn get(&self, key: &Key) -> Result<Option<Credentials>, &'static str> {
            let item = Item::for_key(key)?;
            let mut error = ptr::null_mut();
            let raw = unsafe { (item.api.lookup)(item.schema, ptr::null_mut(), &mut error,
                c"binding".as_ptr(), item.key.as_ptr(), ptr::null::<c_char>()) };
            if raw.is_null() { return check(error, true).map(|_| None); }
            let result = Credentials::from_blob(unsafe { CStr::from_ptr(raw) }.to_bytes());
            unsafe { (item.api.free_password)(raw); }
            check(error, true)?;
            result.map(Some)
        }

        fn put(&self, key: &Key, value: &Credentials) -> Result<(), &'static str> {
            let item = Item::for_key(key)?;
            let mut error = ptr::null_mut();
            let ok = unsafe { (item.api.save)(item.schema, ptr::null(), c"Email IMAP sign-in".as_ptr(),
                value.0.as_ptr().cast(), ptr::null_mut(), &mut error,
                c"binding".as_ptr(), item.key.as_ptr(), ptr::null::<c_char>()) };
            check(error, ok != 0)
        }

        fn remove(&self, key: &Key) -> Result<(), &'static str> {
            let item = Item::for_key(key)?;
            let mut error = ptr::null_mut();
            let ok = unsafe { (item.api.clear)(item.schema, ptr::null_mut(), &mut error,
                c"binding".as_ptr(), item.key.as_ptr(), ptr::null::<c_char>()) };
            check(error, ok != 0)?;
            if self.get(key)?.is_some() { return Err(UNAVAILABLE); }
            Ok(())
        }
    }
}
