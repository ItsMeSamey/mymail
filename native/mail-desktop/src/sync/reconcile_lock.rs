//! Single-flight reconciliation across foreground and background processes.
//! No on-disk guard survives a crash. This is admission, not a new worker:
//! neither OS handle receives requests or carries account or message data.
use std::path::Path;

const BUSY: &str = "A flag refresh is already in progress for this mail profile.";

#[cfg(target_os = "linux")]
pub(super) struct Guard {
    _socket: std::os::unix::net::UnixDatagram,
}

#[cfg(target_os = "linux")]
pub(super) fn try_acquire(profile: &Path, instance: i64) -> Result<Guard, String> {
    use std::os::{
        linux::net::SocketAddrExt,
        unix::{
            fs::MetadataExt,
            net::{SocketAddr, UnixDatagram},
        },
    };
    let file = std::fs::symlink_metadata(profile)
        .map_err(|_| "Cannot identify the registered IMAP profile.")?;
    if !file.is_file() {
        return Err("The registered IMAP profile is not a regular file.".into());
    }
    // Abstract Unix names are process-lifetime resources. Device/inode coalesce
    // hard-linked paths; the instance prevents confusion after file replacement.
    let name = format!(
        "org.smallthingz.email.imap.{:x}.{:x}.{:x}",
        file.dev(),
        file.ino(),
        instance
    );
    let addr = SocketAddr::from_abstract_name(name.as_bytes())
        .map_err(|_| "Cannot identify the IMAP refresh.")?;
    UnixDatagram::bind_addr(&addr)
        .map(|socket| Guard { _socket: socket })
        .map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                BUSY.into()
            } else {
                "Cannot reserve this IMAP refresh.".into()
            }
        })
}

#[cfg(target_os = "windows")]
mod win {
    use super::*;
    use std::{ffi::c_void, ptr};
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn CreateEventW(
            attrs: *const c_void,
            manual: i32,
            initial: i32,
            name: *const u16,
        ) -> *mut c_void;
        fn GetLastError() -> u32;
        fn SetLastError(error: u32);
        fn CloseHandle(handle: *mut c_void) -> i32;
    }
    pub(in crate::sync) struct Guard(*mut c_void);
    impl Drop for Guard {
        fn drop(&mut self) {
            unsafe {
                CloseHandle(self.0);
            }
        }
    }
    pub(in crate::sync) fn try_acquire(_profile: &Path, instance: i64) -> Result<Guard, String> {
        // One named kernel object per randomly identified mirror, shared across
        // application/service processes. No signal, wait or elevated privilege.
        let name: Vec<u16> = format!("Global\\SmallThingz.Email.Imap.Refresh.{instance:x}")
            .encode_utf16()
            .chain(Some(0))
            .collect();
        let (handle, err) = unsafe {
            SetLastError(0);
            let handle = CreateEventW(ptr::null(), 0, 0, name.as_ptr());
            (handle, GetLastError())
        };
        if handle.is_null() {
            return Err("Cannot reserve this IMAP refresh.".into());
        }
        let guard = Guard(handle);
        if err == 183 {
            return Err(BUSY.into());
        } // ERROR_ALREADY_EXISTS; drops the extra handle
        Ok(guard)
    }
}
#[cfg(target_os = "windows")]
pub(super) use win::try_acquire;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sync::integration_tests::Fixture;
    #[test]
    fn saved_profile_owns_exactly_one_finite_admission() {
        let f = Fixture::new();
        let file = f.0.join("profile.db");
        let alias = f.0.join("alias.db");
        std::fs::write(&file, b"unchanged").unwrap();
        std::fs::hard_link(&file, &alias).unwrap();
        let held = try_acquire(&file, -317).unwrap();
        assert!(try_acquire(&alias, -317).is_err());
        drop(held);
        drop(try_acquire(&alias, -317).unwrap());
        assert_eq!(std::fs::read(file).unwrap(), b"unchanged");
    }
    #[test]
    fn another_process_cannot_observe_a_newer_noop_during_a_pending_refresh() {
        const MARKER: &str = "SMALLTHINGZ_TEST_SYNTHETIC_IMAP_ADMISSION";
        if let Some(file) = std::env::var_os(MARKER) {
            assert!(try_acquire(Path::new(&file), -98215).is_err());
            return;
        }
        let f = Fixture::new();
        let file = f.0.join("profile.db");
        std::fs::write(&file, b"synthetic").unwrap();
        let admission = try_acquire(&file, -98215).unwrap();
        let child = std::process::Command::new(std::env::current_exe().unwrap()).args([
            "--exact", "sync::reconcile_lock::tests::another_process_cannot_observe_a_newer_noop_during_a_pending_refresh"
        ]).env(MARKER, &file).output().unwrap();
        assert!(
            child.status.success() && String::from_utf8_lossy(&child.stdout).contains("1 passed"),
            "{}",
            String::from_utf8_lossy(&child.stdout)
        );
        drop(admission);
        assert!(try_acquire(&file, -98215).is_ok());
    }
}
