use super::{folder_collation::FolderCollator, Handle, Result};
use std::cell::OnceCell;
use std::ffi::{c_char, c_int, c_void};

#[path = "store_cursor_long.rs"]
mod cursor_long;
#[path = "subject_collation.rs"]
mod subject_collation;
#[cfg(test)]
pub(crate) use subject_collation::subject_mapping_available;

type Scalar = unsafe extern "C" fn(Handle, c_int, *mut Handle);
type Locale = OnceCell<Option<FolderCollator>>;
const UTF8_DIRECTONLY: c_int = 1 | 0x80000;

#[cfg_attr(target_os = "linux", link(name = "libsqlite3.so.0", kind = "dylib", modifiers = "+verbatim"))]
#[cfg_attr(target_os = "windows", link(name = "winsqlite3", kind = "raw-dylib"))]
unsafe extern "C" {
    fn sqlite3_create_function_v2(
        db: Handle, name: *const c_char, arity: c_int, flags: c_int, data: Handle,
        scalar: Scalar, step: Option<Scalar>, finalizer: Option<unsafe extern "C" fn(Handle)>,
        destroy: Option<unsafe extern "C" fn(Handle)>,
    ) -> c_int;
    fn sqlite3_user_data(context: Handle) -> Handle;
    fn sqlite3_result_error_nomem(context: Handle);
    fn sqlite3_value_type(value: Handle) -> c_int;
    fn sqlite3_value_int(value: Handle) -> c_int;
    fn sqlite3_value_text(value: Handle) -> *const u8;
    fn sqlite3_value_bytes(value: Handle) -> c_int;
    fn sqlite3_result_text(context: Handle, value: *const c_char, size: c_int, destroy: *const c_void);
    fn sqlite3_result_blob(context: Handle, value: *const c_void, size: c_int, destroy: *const c_void);
}

pub(super) fn register(db: Handle) -> Result<()> {
    // SQLite owns the cell and calls destroy on registration failure or close.
    // Only connections that actually list folders need an OS locale.
    let locale = Box::into_raw(Box::new(Locale::new())).cast();
    let rc = unsafe { sqlite3_create_function_v2(db, c"mail_folder_key".as_ptr(), 1, UTF8_DIRECTONLY,
        locale, folder_key, None, None, Some(destroy)) };
    if rc != 0 {
        return Err("Unable to initialize folder sorting.".into());
    }
    let rc = unsafe { sqlite3_create_function_v2(db, c"mail_sender_key".as_ptr(), 4, UTF8_DIRECTONLY,
        std::ptr::null_mut(), sender_key, None, None, None) };
    if rc != 0 { return Err("Unable to initialize sender sorting.".into()); }
    cursor_long::register(db)?;
    subject_collation::register(db);
    Ok(())
}

unsafe extern "C" fn destroy(locale: Handle) {
    drop(unsafe { Box::from_raw(locale.cast::<Locale>()) });
}

unsafe extern "C" fn folder_key(context: Handle, _: c_int, argv: *mut Handle) {
    // Registered with arity 1. All slices are borrowed only during this callback.
    let value = unsafe { *argv };
    let text = unsafe { sqlite3_value_text(value) };
    if text.is_null() { return; } // SQLite leaves the result NULL.
    let count = unsafe { sqlite3_value_bytes(value) };
    let size = count.clamp(0, 2048);
    let bytes = unsafe { std::slice::from_raw_parts(text, size as usize) };
    let locale = unsafe { &*sqlite3_user_data(context).cast::<Locale>() };
    const TRANSIENT: *const c_void = usize::MAX as *const c_void;
    let key = (count == size).then(|| std::str::from_utf8(bytes).ok()).flatten()
        .filter(|name| !name.contains('\0'))
        .and_then(|name| locale.get_or_init(FolderCollator::new).as_ref()?.sort_key(name));
    if let Some(key) = key {
        if let Ok(len) = c_int::try_from(key.len()) {
            unsafe { sqlite3_result_blob(context, key.as_ptr().cast(), len, TRANSIENT) };
            return;
        }
    }
    // TEXT sorts separately from BLOB, so an invalid name or unavailable key
    // always has a stable place. SQL applies its historical NOCASE order here.
    unsafe { sqlite3_result_text(context, text.cast(), size, TRANSIENT) };
}

unsafe extern "C" fn sender_key(context: Handle, _: c_int, argv: *mut Handle) {
    let args = unsafe { std::slice::from_raw_parts(argv, 4) };
    let kind = unsafe { sqlite3_value_type(args[0]) };
    if matches!(kind, 3 | 5) && unsafe { sqlite3_value_type(args[3]) } != 5 {
        let ptr = unsafe { sqlite3_value_text(args[0]) };
        if kind == 3 && ptr.is_null() { unsafe { sqlite3_result_error_nomem(context) }; return; }
        let n = unsafe { sqlite3_value_bytes(args[0]) };
        if kind == 5 || n == 0 {
            let label = unsafe { sqlite3_value_text(args[2]) };
            if label.is_null() { unsafe { sqlite3_result_error_nomem(context) }; return; }
            unsafe { sqlite3_result_text(context,label.cast(),sqlite3_value_bytes(args[2]),usize::MAX as *const c_void) };
            return;
        }
        if (1..=4096).contains(&n) {
            let bytes = unsafe { std::slice::from_raw_parts(ptr,n as usize) };
            if let Some(key) = super::row_meta::checked_sender_key(bytes, unsafe { sqlite3_value_int(args[1]) } != 0) {
                unsafe { sqlite3_result_text(context,key.as_ptr().cast(),key.len() as c_int,usize::MAX as *const c_void) };
                return;
            }
        }
    }
    // Unsupported input leaves the scalar NULL. Folder admission handles visible rows only.
}
