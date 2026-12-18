//! The system file/folder dialog supplies keyboard, accessibility, DPI and locale behavior.
use crate::windows::api::{CoCreateInstance, CoInitializeEx, CoUninitialize, Guid};
use std::{
    ffi::{c_void, OsString},
    os::windows::ffi::OsStringExt,
    path::PathBuf,
    ptr::{null_mut, NonNull},
};

type Raw = *mut c_void;
type Hr = i32;

const FILE_OPEN_DIALOG: Guid =
    Guid(0xdc1c5a9c, 0xe88a, 0x4dde, [0xa5, 0xa1, 0x60, 0xf8, 0x2a, 0x20, 0xae, 0xf7]);
const IFILE_OPEN_DIALOG: Guid =
    Guid(0xd57c7288, 0xd4ad, 0x4768, [0xbe, 0x02, 0x9d, 0x96, 0x95, 0x32, 0xd9, 0x60]);

#[repr(C)]
struct Unknown {
    query_and_add_ref: [*const c_void; 2],
    release: unsafe extern "system" fn(Raw) -> u32,
}
#[repr(C)]
struct FileDialog {
    unknown: Unknown,
    show: unsafe extern "system" fn(Raw, isize) -> Hr,
    file_types_and_events: [*const c_void; 5],
    set_options: unsafe extern "system" fn(Raw, u32) -> Hr,
    get_options: unsafe extern "system" fn(Raw, *mut u32) -> Hr,
    folders_and_name: [*const c_void; 6],
    set_title: unsafe extern "system" fn(Raw, *const u16) -> Hr,
    button_labels: [*const c_void; 2],
    get_result: unsafe extern "system" fn(Raw, *mut Raw) -> Hr,
}
#[repr(C)]
struct ShellItem {
    unknown: Unknown,
    bind_and_parent: [*const c_void; 2],
    display_name: unsafe extern "system" fn(Raw, u32, *mut *mut u16) -> Hr,
}

const _: () = {
    let word = std::mem::size_of::<Raw>();
    assert!(std::mem::size_of::<Guid>() == 16);
    assert!(std::mem::offset_of!(FileDialog, set_options) == 9 * word);
    assert!(std::mem::offset_of!(FileDialog, set_title) == 17 * word);
    assert!(std::mem::offset_of!(FileDialog, get_result) == 20 * word);
    assert!(std::mem::offset_of!(ShellItem, display_name) == 5 * word);
};

#[link(name = "ole32")]
extern "system" {
    fn CoTaskMemFree(memory: Raw);
}
#[link(name = "kernel32")]
extern "system" {
    fn lstrlenW(value: *const u16) -> i32;
}

struct Apartment;
impl Drop for Apartment {
    fn drop(&mut self) { unsafe { CoUninitialize() } }
}
struct Interface<T>(NonNull<*const T>);
impl<T> Interface<T> {
    // Only used with an owned pointer returned for a known COM interface.
    unsafe fn take(raw: Raw) -> Result<Self, String> {
        NonNull::new(raw.cast()).map(Self).ok_or_else(|| "The picker returned no item.".into())
    }
    fn raw(&self) -> Raw { self.0.as_ptr().cast() }
    fn table(&self) -> &T { unsafe { &**self.0.as_ptr() } }
}
impl<T> Drop for Interface<T> {
    fn drop(&mut self) {
        unsafe { ((&**self.0.as_ptr().cast::<*const Unknown>()).release)(self.raw()); }
    }
}

struct Name(NonNull<u16>);
impl Drop for Name {
    fn drop(&mut self) { unsafe { CoTaskMemFree(self.0.as_ptr().cast()) } }
}

fn require(result: Hr, action: &str) -> Result<(), String> {
    if result >= 0 { Ok(()) } else { Err(format!("{action} (0x{:08X}).", result as u32)) }
}

fn accepted(result: Hr) -> Result<bool, String> {
    const CANCELLED: Hr = 0x800704c7u32 as Hr; // HRESULT_FROM_WIN32(ERROR_CANCELLED)
    if result == CANCELLED { Ok(false) } else { require(result, "Cannot show the Mail picker").map(|_| true) }
}

fn options(base: u32, account_file: bool) -> u32 {
    // FOS_FORCEFILESYSTEM | PATHMUSTEXIST | NOCHANGEDIR | DONTADDTORECENT.
    let one = (base & !(0x0200 | 0x0020)) | 0x40 | 0x800 | 0x8 | 0x0200_0000;
    one | if account_file { 0x1000 } else { 0x20 } // FILEMUSTEXIST vs PICKFOLDERS
}

pub(super) fn choose(root: isize, file_title: Option<&str>) -> Result<Option<PathBuf>, String> {
    if root == 0 { return Err("Cannot open the picker without a Mail window.".into()); }
    unsafe {
        require(CoInitializeEx(null_mut(), 2 | 4), "Cannot initialize the Mail picker")?;
        let _apartment = Apartment;
        let mut raw = null_mut();
        require(CoCreateInstance(&FILE_OPEN_DIALOG, null_mut(), 1, &IFILE_OPEN_DIALOG, &mut raw),
            "Cannot create the Mail picker")?;
        let dialog: Interface<FileDialog> = Interface::take(raw)?;
        let mut base = 0;
        require((dialog.table().get_options)(dialog.raw(), &mut base), "Cannot read picker options")?;
        require((dialog.table().set_options)(dialog.raw(), options(base, file_title.is_some())), "Cannot set picker options")?;
        if let Some(caption) = file_title {
            let title = crate::windows::api::wide(caption);
            require((dialog.table().set_title)(dialog.raw(), title.as_ptr()), "Cannot label the account file picker")?;
        }
        if !accepted((dialog.table().show)(dialog.raw(), root))? { return Ok(None); }

        let mut raw = null_mut();
        require((dialog.table().get_result)(dialog.raw(), &mut raw), "Cannot read the selection")?;
        let item: Interface<ShellItem> = Interface::take(raw)?;
        let mut path = null_mut();
        const FILE_SYSTEM_PATH: u32 = 0x8005_8000; // SIGDN_FILESYSPATH
        require((item.table().display_name)(item.raw(), FILE_SYSTEM_PATH, &mut path),
            "Cannot read the selection path")?;
        let name = Name(NonNull::new(path).ok_or("No filesystem path was returned.")?);
        let len = lstrlenW(name.0.as_ptr());
        if !(1..=32_767).contains(&len) { return Err("No filesystem path was returned.".into()); }
        let units = std::slice::from_raw_parts(name.0.as_ptr(), len as usize);
        Ok(Some(PathBuf::from(OsString::from_wide(units))))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cancelled_is_not_an_error_but_other_failures_are() {
        assert_eq!(accepted(0).unwrap(), true);
        assert_eq!(accepted(0x800704c7u32 as Hr).unwrap(), false);
        assert!(accepted(0x80004005u32 as Hr).unwrap_err().contains("80004005"));
    }
    #[test]
    fn file_choice_requires_one_existing_file_not_a_maildir() {
        let file = options(0x0220, true);
        assert_eq!(file & 0x1220, 0x1000);
        assert_eq!(options(0, false) & 0x1220, 0x20);
        assert_eq!(file & 0x0200_0848, 0x0200_0848);
    }
    #[test]
    fn never_opens_an_unowned_dialog() {
        assert!(choose(0, None).is_err() && choose(0, Some(crate::catalog::OPEN_ACCOUNT_FILE)).is_err());
    }
}
