use std::ffi::c_void;
use std::io;
use std::os::windows::ffi::OsStrExt;
use std::path::Path;
use std::ptr;

type Handle = *mut c_void;
const WAIT_OBJECT_0: u32 = 0;
const WAIT_ABANDONED_0: u32 = 0x80;
const WAIT_FAILED: u32 = u32::MAX;
const INFINITE: u32 = u32::MAX;
const SYNCHRONIZE: u32 = 0x0010_0000;
const EVENT_MODIFY_STATE: u32 = 0x0002;
const ERROR_FILE_NOT_FOUND: i32 = 2;
const ERROR_ALREADY_EXISTS: i32 = 183;
const FILE_NOTIFY_CHANGE_FILE_NAME: u32 = 1;
const FILE_NOTIFY_CHANGE_DIR_NAME: u32 = 2;
const FILE_NOTIFY_CHANGE_LAST_WRITE: u32 = 0x10;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateMutexW(attributes: *const c_void, initial_owner: i32, name: *const u16) -> Handle;
    fn ReleaseMutex(handle: Handle) -> i32;
    fn CreateEventW(attributes: *const c_void, manual_reset: i32, initial: i32, name: *const u16) -> Handle;
    fn OpenEventW(access: u32, inherit: i32, name: *const u16) -> Handle;
    fn SetEvent(handle: Handle) -> i32;
    fn CloseHandle(handle: Handle) -> i32;
    fn WaitForSingleObject(handle: Handle, millis: u32) -> u32;
    fn WaitForMultipleObjects(count: u32, handles: *const Handle, all: i32, millis: u32) -> u32;
    fn FindFirstChangeNotificationW(path: *const u16, subtree: i32, filter: u32) -> Handle;
    fn FindCloseChangeNotification(handle: Handle) -> i32;
}

fn named(name: &[u16]) -> Result<*const u16, String> {
    match name.split_last() {
        Some((&0, value)) if !value.is_empty() && !value.contains(&0) => Ok(name.as_ptr()),
        _ => Err("Invalid background service object name.".into()),
    }
}

struct KernelHandle(Handle);

impl Drop for KernelHandle {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

/// Mutex ownership is thread-affine. The raw handle keeps this guard on its acquiring thread.
pub(super) struct Gate(KernelHandle);

impl Gate {
    pub(super) fn lock(name: &[u16]) -> Result<Self, String> {
        let raw = unsafe { CreateMutexW(ptr::null(), 0, named(name)?) };
        if raw.is_null() {
            return Err(format!("Opening the service lock: {}", io::Error::last_os_error()));
        }
        let handle = KernelHandle(raw);
        match unsafe { WaitForSingleObject(handle.0, INFINITE) } {
            WAIT_OBJECT_0 | WAIT_ABANDONED_0 => Ok(Self(handle)),
            WAIT_FAILED => Err(format!("Acquiring the service lock: {}", io::Error::last_os_error())),
            code => Err(format!("Unexpected service lock result {code}")),
        }
    }
}

impl Drop for Gate {
    fn drop(&mut self) {
        unsafe { ReleaseMutex(self.0.0) };
    }
}

pub(super) struct Event(KernelHandle);

impl Event {
    pub(super) fn create(name: &[u16]) -> Result<Self, String> {
        let raw = unsafe { CreateEventW(ptr::null(), 0, 0, named(name)?) };
        let last = io::Error::last_os_error();
        if raw.is_null() {
            return Err(format!("Creating the service event: {last}"));
        }
        let handle = KernelHandle(raw);
        if last.raw_os_error() == Some(ERROR_ALREADY_EXISTS) {
            return Err("The background service is already active.".into());
        }
        Ok(Self(handle))
    }

    pub(super) fn open(name: &[u16]) -> Result<Option<Self>, String> {
        let raw = unsafe { OpenEventW(SYNCHRONIZE | EVENT_MODIFY_STATE, 0, named(name)?) };
        if !raw.is_null() {
            return Ok(Some(Self(KernelHandle(raw))));
        }
        let last = io::Error::last_os_error();
        if last.raw_os_error() == Some(ERROR_FILE_NOT_FOUND) {
            Ok(None)
        } else {
            Err(format!("Opening the service event: {last}"))
        }
    }

    pub(super) fn signal(&self) -> Result<(), String> {
        if unsafe { SetEvent(self.0.0) } == 0 {
            return Err(format!("Signalling the service: {}", io::Error::last_os_error()));
        }
        Ok(())
    }
}

pub(super) struct DirectoryChanges(Handle);

impl DirectoryChanges {
    pub(super) fn maildir_root(path: &Path) -> Result<Self, String> {
        Self::with_filter(path, FILE_NOTIFY_CHANGE_DIR_NAME)
    }

    pub(super) fn open(path: &Path) -> Result<Self, String> {
        Self::with_filter(path, FILE_NOTIFY_CHANGE_FILE_NAME | FILE_NOTIFY_CHANGE_LAST_WRITE)
    }

    fn with_filter(path: &Path, filter: u32) -> Result<Self, String> {
        let mut wide: Vec<_> = path.as_os_str().encode_wide().collect();
        if wide.is_empty() || wide.contains(&0) {
            return Err("Invalid mail directory path.".into());
        }
        wide.push(0);
        let raw = unsafe { FindFirstChangeNotificationW(wide.as_ptr(), 0, filter) };
        if raw as isize == -1 {
            return Err(format!("Opening mail directory notifications: {}", io::Error::last_os_error()));
        }
        Ok(Self(raw))
    }
}

impl Drop for DirectoryChanges {
    fn drop(&mut self) {
        unsafe { FindCloseChangeNotification(self.0) };
    }
}

/// Signal at index zero takes priority over directory input. The caller reopens directory
/// notifications before its next reconciliation, including after a root directory change.
pub(super) enum Wake { Control, Directory }

pub(super) fn wait(event: &Event, dirs: &[DirectoryChanges]) -> Result<Wake, String> {
    let mut handles = [ptr::null_mut(); 4];
    if dirs.len() >= handles.len() {
        return Err("Too many service input directories.".into());
    }
    handles[0] = event.0.0;
    for (slot, directory) in handles[1..].iter_mut().zip(dirs) {
        *slot = directory.0;
    }
    let count = (dirs.len() + 1) as u32;
    let result = unsafe { WaitForMultipleObjects(count, handles.as_ptr(), 0, INFINITE) };
    if result == WAIT_FAILED {
        return Err(format!("Waiting for service input: {}", io::Error::last_os_error()));
    }
    if result >= count {
        return Err(format!("Unexpected service wait result {result}"));
    }
    Ok(if result == WAIT_OBJECT_0 { Wake::Control } else { Wake::Directory })
}
