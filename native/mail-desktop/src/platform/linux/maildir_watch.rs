//! One blocking wait for explicit refreshes and changes to committed Maildir entries.
use std::ffi::CString;
use std::fs::File;
use std::io::{self, Read};
use std::os::fd::{AsRawFd, FromRawFd};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;

pub(super) struct Watch {
    file: File,
    root: i32,
}

impl Watch {
    pub(super) fn arm(source: &Path) -> io::Result<Self> {
        let fd = unsafe { libc::inotify_init1(libc::IN_CLOEXEC) };
        if fd < 0 { return Err(io::Error::last_os_error()); }
        let file = unsafe { File::from_raw_fd(fd) };
        let names = libc::IN_CREATE | libc::IN_DELETE | libc::IN_MOVED_FROM | libc::IN_MOVED_TO;
        let add = |path: &Path, mask| -> io::Result<i32> {
            let name = CString::new(path.as_os_str().as_bytes())?;
            let wd = unsafe { libc::inotify_add_watch(fd, name.as_ptr(),
                libc::IN_ONLYDIR | libc::IN_DONT_FOLLOW | libc::IN_MOVE_SELF | libc::IN_DELETE_SELF | mask) };
            if wd < 0 { Err(io::Error::last_os_error()) } else { Ok(wd) }
        };
        // Observe replacement/recreation before binding children. tmp is a staging area.
        let root = add(source, names)?;
        for sub in ["new", "cur"] {
            match add(&source.join(sub), names | libc::IN_CLOSE_WRITE | libc::IN_ATTRIB) {
                Ok(_) => (),
                Err(e) if e.kind() == io::ErrorKind::NotFound => (),
                Err(e) => return Err(e),
            }
        }
        Ok(Self { file, root })
    }

    fn relevant(&mut self) -> io::Result<bool> {
        let mut buf = [0u8; 4096];
        let len = self.file.read(&mut buf)?;
        let mut events = &buf[..len];
        while !events.is_empty() {
            let size = size_of::<libc::inotify_event>();
            let header = events.get(..size).ok_or(io::ErrorKind::InvalidData)?;
            // Kernel records are whole, variable-length and not necessarily aligned in buf.
            let event = unsafe { header.as_ptr().cast::<libc::inotify_event>().read_unaligned() };
            let (name, rest) = events[size..].split_at_checked(event.len as usize)
                .ok_or(io::ErrorKind::InvalidData)?;
            let name = name.split(|&b| b == 0).next().unwrap_or_default();
            // Unnamed events include overflow and watched-directory retirement.
            if name.is_empty() || if event.wd == self.root {
                name == b"cur" || name == b"new"
            } else {
                !name.starts_with(b".") && event.mask & libc::IN_ISDIR == 0
            } { return Ok(true); }
            events = rest;
        }
        Ok(false)
    }
}

pub(super) enum Wake { Request(UnixStream), Maildir }

pub(super) fn wait(listener: &UnixListener, mut watch: Option<&mut Watch>) -> io::Result<Wake> {
    let mut fds = [libc::pollfd { fd: listener.as_raw_fd(), events: libc::POLLIN, revents: 0 },
        libc::pollfd { fd: watch.as_ref().map_or(-1, |w| w.file.as_raw_fd()), events: libc::POLLIN, revents: 0 }];
    loop {
        let result = unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as _, -1) };
        if result < 0 {
            let e = io::Error::last_os_error();
            if e.kind() == io::ErrorKind::Interrupted { continue; }
            return Err(e);
        }
        // A valid manual request also reconciles all outstanding directory changes.
        if fds[0].revents & libc::POLLIN != 0 {
            match listener.accept() {
                Ok((stream, _)) => return Ok(Wake::Request(stream)),
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => return Err(e),
            }
        }
        if fds.iter().any(|p| p.revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL) != 0) {
            return Err(io::Error::other("Background input is no longer available"));
        }
        if fds[1].revents & libc::POLLIN != 0 {
            if let Some(w) = watch.as_deref_mut() {
                match w.relevant() {
                    Ok(true) => return Ok(Wake::Maildir),
                    Err(e) if e.kind() != io::ErrorKind::Interrupted => return Err(e),
                    _ => (),
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs, path::PathBuf};
    struct Fixture(PathBuf);
    impl Drop for Fixture {
        fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
    }
    fn ready(w: &Watch) -> bool {
        let mut fd = libc::pollfd { fd: w.file.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        let n = unsafe { libc::poll(&mut fd, 1, 0) };
        assert!(n >= 0);
        n == 1
    }

    #[test]
    fn watches_committed_delivery_moves_and_replaced_folders_but_not_staging_or_reads() {
        let temp = Fixture(std::env::temp_dir().join(format!("mail-watch-{}", std::process::id())));
        fs::create_dir(&temp.0).unwrap();
        let source = temp.0.join("source");
        for sub in ["new", "cur", "tmp"] { fs::create_dir_all(source.join(sub)).unwrap(); }
        let listener = UnixListener::bind(temp.0.join("wake")).unwrap();
        let arm = || Watch::arm(&source).unwrap();
        let mut w = arm();
        fs::write(source.join("tmp/id"), b"message").unwrap();
        fs::write(temp.0.join("other-profile.eml"), b"other").unwrap();
        assert!(!ready(&w));
        fs::rename(source.join("tmp/id"), source.join("new/id")).unwrap();
        assert!(ready(&w));
        assert!(matches!(wait(&listener, Some(&mut w)).unwrap(), Wake::Maildir));
        w = arm();
        fs::read(source.join("new/id")).unwrap();
        fs::read_dir(source.join("cur")).unwrap().count();
        assert!(!ready(&w), "a read-only reconciliation must not wake itself");
        fs::rename(source.join("new/id"), source.join("cur/id:2,S")).unwrap();
        assert!(ready(&w));
        assert!(matches!(wait(&listener, Some(&mut w)).unwrap(), Wake::Maildir));
        w = arm();
        assert!(!ready(&w), "one reconciliation covers both halves of a rename");
        fs::remove_dir(source.join("new")).unwrap();
        assert!(ready(&w));
        assert!(w.relevant().unwrap());
        w = arm(); // root still observes recreation while new is absent
        fs::create_dir(source.join("new")).unwrap();
        assert!(ready(&w));
        assert!(w.relevant().unwrap());
        w = arm();
        fs::write(source.join("new/item"), b"next").unwrap();
        assert!(ready(&w));
        let _client = UnixStream::connect(temp.0.join("wake")).unwrap();
        assert!(matches!(wait(&listener, Some(&mut w)).unwrap(), Wake::Request(_)));
        assert!(ready(&w), "accepting a connection alone must not discard its pending delivery");
    }
}
