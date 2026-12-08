//! An advisory lock follows its open file description. The caller keeps the
//! File alive for the operation; closing the last descriptor releases the lock.
use std::{fs::File, io, os::fd::AsRawFd};

pub(super) fn exclusive(file: &File) -> io::Result<()> {
    acquire(file, libc::LOCK_EX)
}

pub(crate) fn try_exclusive(file: &File) -> io::Result<()> {
    acquire(file, libc::LOCK_EX | libc::LOCK_NB)
}

fn acquire(file: &File, flags: libc::c_int) -> io::Result<()> {
    loop {
        // The borrowed File keeps the descriptor valid throughout the syscall.
        if unsafe { libc::flock(file.as_raw_fd(), flags) } == 0 {
            return Ok(());
        }
        let error = io::Error::last_os_error();
        if error.kind() != io::ErrorKind::Interrupted {
            return Err(error);
        }
    }
}

#[cfg(test)]
#[path = "file_lock_tests.rs"]
mod tests;
